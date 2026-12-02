package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.OrderDeliveryLockRegistry;
import com.feijimiao.xianyuassistant.service.OrderReconciliationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

@Slf4j
@Service
public class PendingOrderPollService {

    @Autowired
    private OrderService orderService;

    @Autowired
    private XianyuGoodsOrderMapper orderMapper;

    @Autowired
    private AccountMtopPacer accountMtopPacer;

    @Autowired
    private AccountRiskGuardService riskGuardService;

    @Autowired
    private OrderReconciliationService reconciliationService;

    @Autowired
    private XianyuGoodsConfigMapper goodsConfigMapper;

    @SuppressWarnings("unchecked")
    public int deliverPendingOrders(Long accountId) {
        if (!riskGuardService.isOperationAllowed(accountId, "ORDER_POLL")) {
            return 0;
        }
        accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.BACKGROUND);
        List<Map<String, Object>> pendingOrders = orderService.queryPendingOrders(accountId);
        if (pendingOrders == null || pendingOrders.isEmpty()) {
            return 0;
        }
        syncOrdersToDb(accountId, pendingOrders);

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
            return 0;
        }

        int deliveryCount = 0;
        for (Map<String, Object> order : pendingOrders) {
            try {
                Object commonDataObj = order.get("commonData");
                if (!(commonDataObj instanceof Map)) continue;
                Map<String, Object> commonData = (Map<String, Object>) commonDataObj;

                String orderId = stringValue(commonData.get("orderId"));
                String orderStatus = stringValue(commonData.get("orderStatus"));

                if (orderId == null || !"待发货".equals(orderStatus)) continue;

                String itemId = stringValue(commonData.get("itemId"));
                if (itemId == null || itemId.isBlank() || !autoDeliveryGoodsIds.contains(itemId)) {
                    log.debug("【账号{}】跳过无需自动发货订单: orderId={}, itemId={}", accountId, orderId, itemId);
                    continue;
                }
                try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(accountId, orderId)) {
                    XianyuGoodsOrder existing = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
                    if ((existing != null && Integer.valueOf(1).equals(existing.getState()))
                            || reconciliationService.hasUncertainWsSend(accountId, orderId)) {
                        continue;
                    }
                    if (isBargainNotReadyForDelivery(existing)) {
                        log.info("【账号{}】拼一刀订单尚未完成免拼或未收到待发货阶段，跳过兜底发货: orderId={}, stage={}",
                                accountId, orderId, existing.getBargainStage());
                        continue;
                    }

                    log.info("【账号{}】开始发货: orderId={}, itemId={}", accountId, orderId, itemId);
                    accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.INTERACTIVE);
                    OrderService.ConsignDeliveryResult result =
                            orderService.consignDummyDeliveryWithConfigDetailed(accountId, itemId, orderId);
                    if (result != null && result.isSuccess()) {
                        log.info("【账号{}】凭证发货成功: orderId={}", accountId, orderId);
                        deliveryCount++;
                    } else if (result != null && result.isSkipped()) {
                        log.info("【账号{}】凭证发货跳过: orderId={}, reason={}",
                                accountId, orderId, result.getFailReason());
                    } else {
                        String failReason = result != null ? result.getFailReason() : "虚拟发货结果为空";
                        log.error("【账号{}】凭证发货失败: orderId={}, reason={}", accountId, orderId, failReason);
                    }
                }
            } catch (Exception e) {
                log.warn("【账号{}】处理待发货订单异常: {}", accountId, e.getMessage());
            }
        }
        return deliveryCount;
    }

    @SuppressWarnings("unchecked")
    public void syncOrdersToDb(Long accountId, List<Map<String, Object>> pendingOrders) {
        for (Map<String, Object> order : pendingOrders) {
            try {
                Object commonDataObj = order.get("commonData");
                if (!(commonDataObj instanceof Map)) continue;
                Map<String, Object> commonData = (Map<String, Object>) commonDataObj;

                String orderId = (String) commonData.get("orderId");
                if (orderId == null) continue;

                XianyuGoodsOrder existing = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
                if (existing != null) {
                    if (!isOrderDetailComplete(existing)) {
                        enrichFromDetailApi(accountId, orderId, existing);
                    }
                    continue;
                }

                XianyuGoodsOrder record = buildOrderRecord(accountId, order);
                orderMapper.insert(record);
                log.info("【账号{}】同步新订单到DB: orderId={}", accountId, orderId);

                if (!isOrderDetailComplete(record)) {
                    enrichFromDetailApi(accountId, orderId, record);
                }
            } catch (Exception e) {
                log.warn("【账号{}】同步订单异常: {}", accountId, e.getMessage());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private XianyuGoodsOrder buildOrderRecord(Long accountId, Map<String, Object> order) {
        Object commonDataObj = order.get("commonData");
        Map<String, Object> commonData = (Map<String, Object>) commonDataObj;

        String orderId = (String) commonData.get("orderId");
        String itemId = (String) commonData.get("itemId");
        String orderStatus = (String) commonData.get("orderStatus");

        String buyerNick = null;
        String buyerUserId = null;
        Object buyerInfoObj = order.get("buyerInfoVO");
        if (buyerInfoObj instanceof Map) {
            Map<String, Object> buyerInfo = (Map<String, Object>) buyerInfoObj;
            buyerNick = (String) buyerInfo.get("userNick");
            buyerUserId = (String) buyerInfo.get("userId");
        }

        String goodsTitle = null;
        Object itemVOObj = order.get("itemVO");
        if (itemVOObj instanceof Map) {
            Map<String, Object> itemVO = (Map<String, Object>) itemVOObj;
            goodsTitle = (String) itemVO.get("title");
        }

        String totalPrice = null;
        Integer buyNum = null;
        Object priceVOObj = order.get("priceVO");
        if (priceVOObj instanceof Map) {
            Map<String, Object> priceVO = (Map<String, Object>) priceVOObj;
            Object tp = priceVO.get("totalPrice");
            if (tp instanceof String) totalPrice = (String) tp;
            Object bn = priceVO.get("buyNum");
            if (bn instanceof String) {
                try { buyNum = Integer.parseInt((String) bn); } catch (Exception e) { buyNum = 1; }
            } else if (bn instanceof Number) {
                buyNum = ((Number) bn).intValue();
            }
        }

        XianyuGoodsOrder record = new XianyuGoodsOrder();
        record.setXianyuAccountId(accountId);
        record.setOrderId(orderId);
        record.setXyGoodsId(itemId);
        record.setPnmId("api_" + orderId);
        record.setBuyerUserId(buyerUserId);
        record.setBuyerUserName(buyerNick);
        record.setGoodsTitle(goodsTitle);
        record.setTotalPrice(totalPrice);
        record.setBuyNum(buyNum);
        record.setState("待发货".equals(orderStatus) ? 0 : 1);
        record.setConfirmState(0);

        String createTime = (String) commonData.get("createTime");
        String payTime = (String) commonData.get("paySuccessTime");
        if (createTime != null) record.setOrderCreateTime(createTime);
        if (payTime != null) record.setPaySuccessTime(payTime);

        return record;
    }

    @SuppressWarnings("unchecked")
    private void enrichFromDetailApi(Long accountId, String orderId, XianyuGoodsOrder existing) {
        try {
            if (existing != null && isOrderDetailComplete(existing)) {
                return;
            }
            accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.BACKGROUND);
            Map<String, Object> detailMap = orderService.getOrderDetailMap(accountId, orderId);
            if (detailMap == null) return;

            Object moduleObj = detailMap.get("module");
            if (!(moduleObj instanceof Map)) return;
            Map<String, Object> module = (Map<String, Object>) moduleObj;

            String buyerUserName = null;
            String buyerUserId = null;
            Object merchantBuyerVO = module.get("merchantBuyerVO");
            if (merchantBuyerVO instanceof Map) {
                Map<String, Object> buyer = (Map<String, Object>) merchantBuyerVO;
                Object userNick = buyer.get("userNick");
                if (userNick instanceof String) buyerUserName = (String) userNick;
                Object uid = buyer.get("userId");
                if (uid instanceof String) buyerUserId = (String) uid;
            }

            String orderCreateTime = null;
            String paySuccessTime = null;
            String consignTime = null;
            Object merchantCommonData = module.get("merchantCommonData");
            if (merchantCommonData instanceof Map) {
                Map<String, Object> cd = (Map<String, Object>) merchantCommonData;
                Object ct = cd.get("createTime");
                if (ct instanceof String) orderCreateTime = (String) ct;
                Object pt = cd.get("paySuccessTime");
                if (pt instanceof String) paySuccessTime = (String) pt;
                Object ct2 = cd.get("consignTime");
                if (ct2 instanceof String) consignTime = (String) ct2;
            }

            String goodsTitle = null;
            String skuName = null;
            Object merchantItemVO = module.get("merchantItemVO");
            if (merchantItemVO instanceof Map) {
                Map<String, Object> merchantItem = (Map<String, Object>) merchantItemVO;
                Object title = merchantItem.get("title");
                if (title instanceof String) goodsTitle = (String) title;
                Object sku = merchantItem.get("skuText");
                if (sku instanceof String) skuName = (String) sku;
            }

            String totalPrice = null;
            Integer buyNum = null;
            Object merchantPriceVO = module.get("merchantPriceVO");
            if (merchantPriceVO instanceof Map) {
                Map<String, Object> priceVO = (Map<String, Object>) merchantPriceVO;
                Object tp = priceVO.get("totalPrice");
                if (tp instanceof String) totalPrice = (String) tp;
                Object bn = priceVO.get("buyNum");
                if (bn instanceof String) {
                    try { buyNum = Integer.parseInt((String) bn); } catch (Exception e) { buyNum = 1; }
                } else if (bn instanceof Number) {
                    buyNum = ((Number) bn).intValue();
                }
            }

            if (existing == null) {
                existing = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
            }
            if (existing == null) return;

            orderMapper.updateOrderDetail(existing.getId(), buyerUserName, orderCreateTime, paySuccessTime, consignTime, skuName, goodsTitle, totalPrice, buyNum);
            log.info("【账号{}】从详情API补充订单字段: orderId={}", accountId, orderId);
        } catch (Exception e) {
            log.warn("【账号{}】补充订单详情异常: orderId={}", accountId, orderId, e);
        }
    }

    private boolean isOrderDetailComplete(XianyuGoodsOrder existing) {
        return existing != null
                && existing.getBuyerUserName() != null && !existing.getBuyerUserName().isBlank()
                && existing.getPaySuccessTime() != null && !existing.getPaySuccessTime().isBlank()
                && existing.getGoodsTitle() != null && !existing.getGoodsTitle().isBlank();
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
