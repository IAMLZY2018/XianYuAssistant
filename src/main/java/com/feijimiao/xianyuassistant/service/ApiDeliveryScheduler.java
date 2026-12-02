package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Service
public class ApiDeliveryScheduler {

    @Autowired
    private WebSocketService webSocketService;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PendingOrderPollService pendingOrderPollService;
    @Autowired
    private XianyuAccountMapper accountMapper;
    @Autowired
    private XianyuGoodsConfigMapper goodsConfigMapper;
    @Autowired
    private XianyuGoodsOrderMapper orderMapper;
    @Autowired
    private AccountRiskGuardService riskGuardService;
    @Autowired
    private AccountMtopPacer accountMtopPacer;
    @Autowired
    private OrderReconciliationService reconciliationService;
    @Autowired(required = false)
    private EmailNotifyService emailNotifyService;

    private final AtomicBoolean running = new AtomicBoolean();
    private final ConcurrentHashMap<Long, Long> nextPollTime = new ConcurrentHashMap<>();

    @Scheduled(fixedDelay = 5_000L, initialDelay = 60_000L)
    public void scheduledApiDelivery() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            List<XianyuAccount> accounts = accountMapper.selectList(null);
            if (accounts == null || accounts.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            for (XianyuAccount account : accounts) {
                Long accountId = account.getId();
                if (accountId == null || !Integer.valueOf(1).equals(account.getStatus())
                        || !riskGuardService.isOperationAllowed(accountId, "ORDER_POLL")) {
                    continue;
                }
                long dueAt = nextPollTime.getOrDefault(accountId, 0L);
                if (now < dueAt) {
                    continue;
                }
                nextPollTime.put(accountId, now + ThreadLocalRandom.current().nextLong(30_000L, 55_001L));
                if (!webSocketService.isConnected(accountId)) {
                    try {
                        pollAndDeliver(accountId);
                        staggerAccounts();
                    } catch (Exception e) {
                        log.warn("【账号{}】API发货轮询异常: {}", accountId, e.getMessage());
                    }
                }
            }
        } finally {
            running.set(false);
        }
    }

    @SuppressWarnings("unchecked")
    private void pollAndDeliver(Long accountId) {
        if (!riskGuardService.isOperationAllowed(accountId, "ORDER_POLL")) {
            return;
        }
        accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.BACKGROUND);
        List<Map<String, Object>> pendingOrders = orderService.queryPendingOrders(accountId);
        if (pendingOrders == null || pendingOrders.isEmpty()) {
            return;
        }

        pendingOrderPollService.syncOrdersToDb(accountId, pendingOrders);

        List<XianyuGoodsConfig> goodsConfigs = goodsConfigMapper.selectByAccountId(accountId);
        Set<String> autoDeliveryGoodsIds = new HashSet<>();
        if (goodsConfigs != null) {
            for (XianyuGoodsConfig config : goodsConfigs) {
                if (Integer.valueOf(1).equals(config.getXianyuAutoDeliveryOn())) {
                    autoDeliveryGoodsIds.add(config.getXyGoodsId());
                }
            }
        }
        if (autoDeliveryGoodsIds.isEmpty()) {
            return;
        }

        List<Map<String, Object>> toDeliver = new ArrayList<>();
        for (Map<String, Object> order : pendingOrders) {
            try {
                Object commonDataObj = order.get("commonData");
                if (!(commonDataObj instanceof Map<?, ?> commonData)) continue;

                String orderId = stringValue(commonData.get("orderId"));
                String orderStatus = stringValue(commonData.get("orderStatus"));
                String itemId = stringValue(commonData.get("itemId"));
                if (orderId == null || !"待发货".equals(orderStatus)
                        || itemId == null || !autoDeliveryGoodsIds.contains(itemId)) {
                    continue;
                }
                XianyuGoodsOrder existing = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
                if ((existing != null && (Integer.valueOf(1).equals(existing.getState())
                        || Integer.valueOf(-1).equals(existing.getState())))
                        || reconciliationService.hasUncertainWsSend(accountId, orderId)
                        || isBargainNotReadyForDelivery(existing)) {
                    continue;
                }
                toDeliver.add(order);
            } catch (Exception e) {
                log.warn("【账号{}】筛选待发货订单异常: {}", accountId, e.getMessage());
            }
        }
        if (toDeliver.isEmpty()) {
            return;
        }

        log.info("【账号{}】API发货: 发现{}笔待发货订单(WS未连接)", accountId, toDeliver.size());
        int randomDelay = firstDeliveryDelaySeconds();
        try {
            Thread.sleep(randomDelay * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }

        for (int i = 0; i < toDeliver.size(); i++) {
            Map<String, Object> order = toDeliver.get(i);
            try {
                Map<String, Object> commonData = (Map<String, Object>) order.get("commonData");
                String orderId = stringValue(commonData.get("orderId"));
                String itemId = stringValue(commonData.get("itemId"));
                try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(accountId, orderId)) {
                    XianyuGoodsOrder latest = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
                    if ((latest != null && (Integer.valueOf(1).equals(latest.getState())
                            || Integer.valueOf(-1).equals(latest.getState())))
                            || reconciliationService.hasUncertainWsSend(accountId, orderId)
                            || isBargainNotReadyForDelivery(latest)) {
                        continue;
                    }
                    log.info("【账号{}】API发货[{}/{}]: orderId={}, itemId={}", accountId, i + 1, toDeliver.size(), orderId, itemId);
                    accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.INTERACTIVE);
                    OrderService.ConsignDeliveryResult result =
                            orderService.consignDummyDeliveryWithConfigDetailed(accountId, itemId, orderId);
                    if (result != null && result.isSuccess()) {
                        if (result.isTruncated()) {
                            log.warn("【账号{}】API兜底发货成功但内容已截断: orderId={}", accountId, orderId);
                            notifyDeliveryFailureSafely(itemId, orderId,
                                    "API兜底发货成功但内容超过闲鱼200字限制已截断，请登录后台核对完整内容并联系买家补发");
                        }
                    } else if (result != null && result.isSkipped()) {
                        log.info("【账号{}】API发货跳过: orderId={}, reason={}",
                                accountId, orderId, result.getFailReason());
                    } else {
                        String failReason = result != null ? result.getFailReason() : "虚拟发货结果为空";
                        log.error("【账号{}】API发货失败: orderId={}, reason={}", accountId, orderId, failReason);
                        notifyDeliveryFailureSafely(itemId, orderId, failReason);
                    }
                }
                if (i < toDeliver.size() - 1) {
                    staggerOrders();
                }
            } catch (Exception e) {
                log.warn("【账号{}】API发货异常: {}", accountId, e.getMessage());
            }
        }
    }

    int firstDeliveryDelaySeconds() {
        return ThreadLocalRandom.current().nextInt(20, 31);
    }

    void staggerAccounts() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(2_000L, 5_001L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void staggerOrders() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(5_000L, 10_001L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void notifyDeliveryFailureSafely(String itemId, String orderId, String failReason) {
        if (emailNotifyService == null) {
            return;
        }
        try {
            emailNotifyService.sendAutoDeliveryFailEmail(null, itemId, orderId, failReason);
        } catch (Exception e) {
            log.warn("【订单{}】发送自动发货告警邮件失败: {}", orderId, e.getMessage());
        }
    }

    private boolean isBargainNotReadyForDelivery(XianyuGoodsOrder existing) {
        if (existing == null || !Integer.valueOf(1).equals(existing.getIsBargain())) {
            return false;
        }
        String stage = existing.getBargainStage();
        return !"free_shipping_succeeded".equals(stage) && !"ready".equals(stage);
    }

    private String stringValue(Object value) {
        return value == null ? null : value.toString();
    }
}
