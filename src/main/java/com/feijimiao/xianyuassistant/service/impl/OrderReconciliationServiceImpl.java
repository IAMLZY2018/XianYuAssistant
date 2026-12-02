package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.entity.XianyuOrderReconciliation;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuOrderReconciliationMapper;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.OrderReconciliationService;
import com.feijimiao.xianyuassistant.service.OrderService;
import com.feijimiao.xianyuassistant.utils.SensitiveMaskUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class OrderReconciliationServiceImpl implements OrderReconciliationService {

    private static final String CONFIRM_SHIPMENT_ONLY = "confirm_shipment_only";
    private static final String UNCERTAIN_WS_SEND = "uncertain_ws_send";
    private static final int BATCH_LIMIT = 100;

    @Autowired
    private XianyuOrderReconciliationMapper reconciliationMapper;
    @Autowired
    private XianyuGoodsOrderMapper orderMapper;
    @Autowired
    private OrderService orderService;
    @Autowired
    private AccountMtopPacer accountMtopPacer;
    @Autowired
    private AccountRiskGuardService riskGuardService;
    @Autowired(required = false)
    private EmailNotifyService emailNotifyService;

    @Override
    public void recordPendingReconciliation(Long accountId, String orderId, String kind, String reason) {
        if (accountId == null || orderId == null || orderId.isBlank() || kind == null || kind.isBlank()) {
            return;
        }
        XianyuOrderReconciliation item = new XianyuOrderReconciliation();
        item.setXianyuAccountId(accountId);
        item.setOrderId(orderId);
        item.setKind(kind);
        item.setStatus("pending");
        item.setAttemptCount(0);
        item.setLastError(safeReason(reason));
        reconciliationMapper.upsert(item);
    }

    @Override
    public void recordUncertainWsSend(Long accountId, String orderId, String reason) {
        if (accountId == null || orderId == null || orderId.isBlank()) {
            return;
        }
        XianyuOrderReconciliation item = new XianyuOrderReconciliation();
        item.setXianyuAccountId(accountId);
        item.setOrderId(orderId);
        item.setKind(UNCERTAIN_WS_SEND);
        item.setStatus("manual_required");
        item.setAttemptCount(0);
        item.setLastError(safeReason(reason));
        reconciliationMapper.upsert(item);
        String notificationReason = safeReason(reason);
        if (notificationReason == null || notificationReason.isBlank()) {
            notificationReason = "发货消息 ACK 超时，需人工核对是否已送达；系统已暂停自动重发";
        }
        notifyFailure(accountId, orderId, notificationReason);
    }

    @Override
    public boolean hasUncertainWsSend(Long accountId, String orderId) {
        return accountId != null && orderId != null && !orderId.isBlank()
                && reconciliationMapper.selectBlockingUncertainSend(accountId, orderId) != null;
    }

    @Override
    @Scheduled(fixedDelay = 30_000L, initialDelay = 45_000L)
    public void runReconciliationScan() {
        List<XianyuOrderReconciliation> pending = reconciliationMapper.selectPendingConfirmations(BATCH_LIMIT);
        for (XianyuOrderReconciliation item : pending) {
            // Selector and guard both exclude uncertain_ws_send. Never replay a chat message here.
            if (!CONFIRM_SHIPMENT_ONLY.equals(item.getKind())) {
                continue;
            }
            reconcileConfirmation(item);
        }
    }

    private void reconcileConfirmation(XianyuOrderReconciliation item) {
        try {
            XianyuGoodsOrder existing = orderMapper.selectByAccountIdAndOrderId(
                    item.getXianyuAccountId(), item.getOrderId());
            if (existing != null && Integer.valueOf(1).equals(existing.getConfirmState())) {
                reconciliationMapper.markResolved(item.getId(), "本地确认状态已完成");
                return;
            }

            if (!riskGuardService.isOperationAllowed(item.getXianyuAccountId(), "ORDER_CONFIRM")) {
                return;
            }
            accountMtopPacer.acquireSlotAndWait(String.valueOf(item.getXianyuAccountId()),
                    AccountMtopPacer.PacingTier.BACKGROUND);

            String result = orderService.confirmShipment(item.getXianyuAccountId(), item.getOrderId());
            if (result != null) {
                orderMapper.updateConfirmState(item.getXianyuAccountId(), item.getOrderId());
                reconciliationMapper.markResolved(item.getId(), "补偿确认发货成功");
                log.info("【账号{}】订单确认发货补偿成功: orderId={}", item.getXianyuAccountId(), item.getOrderId());
                return;
            }
            recordRetryFailure(item, "确认发货接口返回失败");
        } catch (Exception e) {
            recordRetryFailure(item, e.getMessage() == null ? "确认发货补偿异常" : e.getMessage());
        }
    }

    private void recordRetryFailure(XianyuOrderReconciliation item, String error) {
        int nextAttempt = (item.getAttemptCount() == null ? 0 : item.getAttemptCount()) + 1;
        reconciliationMapper.recordRetryFailure(item.getId(), safeReason(error));
        if (nextAttempt >= 5) {
            notifyFailure(item.getXianyuAccountId(), item.getOrderId(), "确认发货补偿连续失败 5 次，已转人工处理");
            log.error("【账号{}】订单确认发货补偿达到重试上限，转人工: orderId={}",
                    item.getXianyuAccountId(), item.getOrderId());
        }
    }

    private String safeReason(String reason) {
        if (reason == null) {
            return null;
        }
        String safe = SensitiveMaskUtils.maskText(reason);
        return safe.length() <= 1000 ? safe : safe.substring(0, 1000);
    }

    private void notifyFailure(Long accountId, String orderId, String reason) {
        log.error("【账号{}】订单补偿告警: orderId={}, reason={}", accountId, orderId, reason);
        if (emailNotifyService == null) {
            return;
        }
        try {
            emailNotifyService.sendAutoDeliveryFailEmail(null, null, orderId, reason);
        } catch (Exception e) {
            log.warn("【账号{}】订单补偿告警邮件发送失败: orderId={}", accountId, orderId, e);
        }
    }
}
