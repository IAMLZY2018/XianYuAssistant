package com.feijimiao.xianyuassistant.service.impl;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.OrderDeliveryLockRegistry;
import com.feijimiao.xianyuassistant.service.OrderReconciliationService;
import com.feijimiao.xianyuassistant.service.OrderService;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryContext;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryStrategyResolver;
import com.feijimiao.xianyuassistant.service.delivery.OrderDetailFetcher;
import com.feijimiao.xianyuassistant.utils.SensitiveMaskUtils;
import com.feijimiao.xianyuassistant.utils.XianyuApiCallUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.feijimiao.xianyuassistant.service.AccountService;

/**
 * 订单服务实现
 */
@Slf4j
@Service
public class OrderServiceImpl implements OrderService {
    
    @Autowired
    private AccountService accountService;
    
    @Autowired
    private XianyuApiCallUtils xianyuApiCallUtils;

    @Autowired
    private XianyuGoodsOrderMapper orderMapper;

    @Autowired
    private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;

    @Autowired
    private DeliveryStrategyResolver deliveryStrategyResolver;

    @Autowired
    private OrderDetailFetcher orderDetailFetcher;

    @Lazy
    @Autowired
    private OrderReconciliationService reconciliationService;
    
    private final ObjectMapper objectMapper = new ObjectMapper();
    
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    
    @Override
    public String confirmShipment(Long accountId, String orderId) {
        return confirmShipmentToXianyu(accountId, orderId);
    }

    @Override
    public String consignDummyDelivery(Long accountId, String orderId, String tradeText, List<String> imageUrls) {
        try {
            log.info("【账号{}】开始调用闲鱼新发货API(虚拟发货): orderId={}", accountId, orderId);

            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                log.error("【账号{}】未找到Cookie", accountId);
                return null;
            }

            String limitedText = tradeText;
            if (limitedText != null && limitedText.length() > 200) {
                int originalLength = limitedText.length();
                limitedText = limitedText.substring(0, 200);
                log.warn("【账号{}】虚拟发货内容超过闲鱼200字限制，已截断: orderId={}, originalLen={}",
                        accountId, orderId, originalLength);
            }

            List<String> limitedImages = new ArrayList<>();
            if (imageUrls != null && !imageUrls.isEmpty()) {
                int limit = Math.min(imageUrls.size(), 3);
                limitedImages = imageUrls.subList(0, limit);
                if (imageUrls.size() > 3) {
                    log.info("【账号{}】发货图片超过3张，已截断", accountId);
                }
            }

            String picListJson;
            if (limitedImages.isEmpty()) {
                picListJson = "[]";
            } else {
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < limitedImages.size(); i++) {
                    if (i > 0) sb.append(",");
                    sb.append("\"").append(limitedImages.get(i)).append("\"");
                }
                sb.append("]");
                picListJson = sb.toString();
            }

            Map<String, Object> dataMap = new HashMap<>();
            dataMap.put("orderId", orderId);
            dataMap.put("tradeText", limitedText != null ? limitedText : "");
            dataMap.put("picList", picListJson);
            dataMap.put("newUnconsign", true);

            Map<String, String> extraHeaders = new HashMap<>();
            extraHeaders.put("idle_site_biz_code", "COMMONPRO");
            extraHeaders.put("Origin", "https://seller.goofish.com");
            extraHeaders.put("Referer", "https://seller.goofish.com/?site=COMMONPRO");

            XianyuApiCallUtils.ApiCallResult result = xianyuApiCallUtils.callApiWithRetry(
                    accountId,
                    "mtop.taobao.idle.logistics.merchant.consign.dummy",
                    dataMap,
                    cookieStr,
                    extraHeaders
            );

            if (!result.isSuccess()) {
                String errorMsg = result.getErrorMessage();
                log.error("【账号{}】❌ 闲鱼新发货API失败: {}", accountId, SensitiveMaskUtils.maskText(errorMsg));

                if (result.isTokenExpired()) {
                    log.error("【账号{}】虚拟发货失败：Cookie/令牌已过期，需更新Cookie后重试: orderId={}",
                            accountId, orderId);
                    return null;
                }

                if (errorMsg != null && (errorMsg.contains("ORDER_ALREADY_DELIVERY")
                        || errorMsg.contains("已发货成功"))) {
                    log.info("【账号{}】订单已发货，视为虚拟发货成功: orderId={}", accountId, orderId);
                    return "虚拟发货成功(已发货)";
                }

                return null;
            }

            Map<String, Object> responseData = result.extractData();
            if (responseData != null) {
                log.info("【账号{}】✅ 闲鱼新发货API成功: orderId={}", accountId, orderId);
                return "虚拟发货成功";
            } else {
                log.error("【账号{}】响应数据格式错误", accountId);
                return null;
            }

        } catch (Exception e) {
            log.error("【账号{}】调用闲鱼新发货API异常: orderId={}", accountId, orderId, e);
            return null;
        }
    }
    
    @Override
    public String confirmShipmentToXianyu(Long accountId, String orderId) {
        try {
            log.info("【账号{}】开始调用闲鱼API确认发货: orderId={}", accountId, orderId);
            
            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                log.error("【账号{}】未找到Cookie", accountId);
                return null;
            }
            
            Map<String, Object> dataMap = new HashMap<>();
            dataMap.put("orderId", orderId);
            dataMap.put("tradeText", "");
            dataMap.put("picList", new ArrayList<>());
            dataMap.put("newUnconsign", true);
            
            log.info("【账号{}】data参数: {}", accountId, dataMap);
            
            XianyuApiCallUtils.ApiCallResult result = xianyuApiCallUtils.callApiWithRetry(
                    accountId, 
                    "mtop.taobao.idle.logistic.consign.dummy", 
                    dataMap, 
                    cookieStr
            );
            
            if (!result.isSuccess()) {
                String errorMsg = result.getErrorMessage();
                log.error("【账号{}】❌ 闲鱼API确认发货失败: {}",
                        accountId, SensitiveMaskUtils.maskText(errorMsg));
                
                if (result.isTokenExpired()) {
                    log.error("【账号{}】确认发货失败：Cookie/令牌已过期，需更新Cookie后重试: orderId={}",
                            accountId, orderId);
                    return null;
                }

                if (errorMsg != null && (errorMsg.contains("ORDER_ALREADY_DELIVERY")
                        || errorMsg.contains("已发货成功"))) {
                    log.info("【账号{}】订单已发货，视为确认成功: orderId={}", accountId, orderId);
                    return "确认发货成功(已发货)";
                }
                
                return null;
            }
            
            Map<String, Object> responseData = result.extractData();
            if (responseData != null) {
                log.info("【账号{}】✅ 闲鱼API确认发货成功: orderId={}", accountId, orderId);
                return "确认发货成功";
            } else {
                log.error("【账号{}】响应数据格式错误", accountId);
                return null;
            }
            
        } catch (Exception e) {
            log.error("【账号{}】调用闲鱼API确认发货异常: orderId={}", accountId, orderId, e);
            return null;
        }
    }

    @Override
    public String getOrderDetail(Long accountId, String orderId) {
        try {
            log.info("【账号{}】开始获取订单详情: orderId={}", accountId, orderId);

            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                log.error("【账号{}】未找到Cookie", accountId);
                return null;
            }

            Map<String, Object> dataMap = new HashMap<>();
            dataMap.put("tid", orderId);

            XianyuApiCallUtils.ApiCallResult result = xianyuApiCallUtils.callApiWithRetry(
                    accountId,
                    "mtop.taobao.idle.trade.merchant.full.info",
                    dataMap,
                    cookieStr
            );

            if (!result.isSuccess()) {
                log.warn("【账号{}】获取订单详情失败: orderId={}, error={}", accountId, orderId, result.getErrorMessage());
                return null;
            }

            Map<String, Object> responseData = result.extractData();
            if (responseData == null) {
                log.warn("【账号{}】订单详情响应数据为空: orderId={}", accountId, orderId);
                return null;
            }

            String json = objectMapper.writeValueAsString(responseData);
            log.info("【账号{}】获取订单详情成功: orderId={}", accountId, orderId);

            updateOrderDetailFromApi(accountId, orderId, responseData);

            return json;
        } catch (Exception e) {
            log.error("【账号{}】获取订单详情异常: orderId={}", accountId, orderId, e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private void updateOrderDetailFromApi(Long accountId, String orderId, Map<String, Object> responseData) {
        try {
            XianyuGoodsOrder order = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
            if (order == null) {
                log.debug("【账号{}】本地无此订单记录，跳过更新: orderId={}", accountId, orderId);
                return;
            }

            Object moduleObj = responseData.get("module");
            if (!(moduleObj instanceof Map)) return;
            Map<String, Object> module = (Map<String, Object>) moduleObj;

            String buyerUserName = null;
            Object merchantBuyerVO = module.get("merchantBuyerVO");
            if (merchantBuyerVO instanceof Map) {
                Map<String, Object> buyer = (Map<String, Object>) merchantBuyerVO;
                Object userNick = buyer.get("userNick");
                if (userNick instanceof String) buyerUserName = (String) userNick;
            }

            String orderCreateTime = null;
            String paySuccessTime = null;
            String consignTime = null;
            Object merchantCommonData = module.get("merchantCommonData");
            if (merchantCommonData instanceof Map) {
                Map<String, Object> commonData = (Map<String, Object>) merchantCommonData;
                Object ct = commonData.get("createTime");
                if (ct instanceof String) orderCreateTime = (String) ct;
                Object pt = commonData.get("paySuccessTime");
                if (pt instanceof String) paySuccessTime = (String) pt;
                Object ct2 = commonData.get("consignTime");
                if (ct2 instanceof String) consignTime = (String) ct2;
            }

            String goodsTitle = null;
            Object merchantItemVO = module.get("merchantItemVO");
            if (merchantItemVO instanceof Map) {
                Map<String, Object> merchantItem = (Map<String, Object>) merchantItemVO;
                Object title = merchantItem.get("title");
                if (title instanceof String) goodsTitle = (String) title;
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

            orderMapper.updateOrderDetail(order.getId(), buyerUserName, orderCreateTime, paySuccessTime, consignTime, null, goodsTitle, totalPrice, buyNum);
            log.info("【账号{}】从API更新订单详情成功: orderId={}", accountId, orderId);
        } catch (Exception e) {
            log.warn("【账号{}】更新订单详情失败: orderId={}", accountId, orderId, e);
        }
    }

    @Override
    public String getOrderDetailFromLocal(Long accountId, String orderId) {
        try {
            XianyuGoodsOrder order = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
            if (order == null) {
                log.warn("【账号{}】本地未找到订单: orderId={}", accountId, orderId);
                return null;
            }
            Map<String, Object> result = new HashMap<>();
            result.put("orderId", order.getOrderId());
            result.put("xyGoodsId", order.getXyGoodsId());
            result.put("goodsTitle", order.getGoodsTitle());
            result.put("buyerUserName", order.getBuyerUserName());
            result.put("content", order.getContent());
            result.put("state", order.getState());
            result.put("failReason", order.getFailReason());
            result.put("confirmState", order.getConfirmState());
            result.put("createTime", order.getCreateTime());
            result.put("skuName", order.getSkuName());
            result.put("orderCreateTime", order.getOrderCreateTime());
            result.put("paySuccessTime", order.getPaySuccessTime());
            result.put("consignTime", order.getConsignTime());
            result.put("totalPrice", order.getTotalPrice());
            result.put("buyNum", order.getBuyNum());
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            log.error("【账号{}】获取本地订单详情异常: orderId={}", accountId, orderId, e);
            return null;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> queryPendingOrders(Long accountId) {
        try {
            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                log.error("【账号{}】未找到Cookie", accountId);
                return List.of();
            }

            Map<String, Object> dataMap = new HashMap<>();
            dataMap.put("pageNumber", 1);
            dataMap.put("rowsPerPage", 20);
            dataMap.put("orderIds", "");
            dataMap.put("queryCode", "NOT_SHIP");
            dataMap.put("orderSearchParam", "{}");

            Map<String, String> extraHeaders = new HashMap<>();
            extraHeaders.put("idle_site_biz_code", "COMMONPRO");
            extraHeaders.put("Origin", "https://seller.goofish.com");
            extraHeaders.put("Referer", "https://seller.goofish.com/?site=COMMONPRO");

            Map<String, String> extraQueryParams = new HashMap<>();
            extraQueryParams.put("type", "json");
            extraQueryParams.put("valueType", "string");

            XianyuApiCallUtils.ApiCallResult result = xianyuApiCallUtils.callApiWithRetry(
                    accountId,
                    "mtop.taobao.idle.trade.merchant.sold.get",
                    dataMap,
                    cookieStr,
                    extraHeaders,
                    extraQueryParams
            );

            if (!result.isSuccess()) {
                log.warn("【账号{}】查询待发货订单失败: {}", accountId, result.getErrorMessage());
                return List.of();
            }

            Map<String, Object> responseData = result.extractData();
            if (responseData == null) {
                return List.of();
            }

            Object moduleObj = responseData.get("module");
            if (!(moduleObj instanceof Map)) return List.of();
            Map<String, Object> module = (Map<String, Object>) moduleObj;

            Object itemsObj = module.get("items");
            if (!(itemsObj instanceof List)) return List.of();
            return (List<Map<String, Object>>) itemsObj;
        } catch (Exception e) {
            log.error("【账号{}】查询待发货订单异常", accountId, e);
            return List.of();
        }
    }

    @Override
    public Map<String, Object> getOrderDetailMap(Long accountId, String orderId) {
        try {
            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                return null;
            }

            Map<String, Object> dataMap = new HashMap<>();
            dataMap.put("tid", orderId);

            XianyuApiCallUtils.ApiCallResult result = xianyuApiCallUtils.callApiWithRetry(
                    accountId,
                    "mtop.taobao.idle.trade.merchant.full.info",
                    dataMap,
                    cookieStr
            );

            if (!result.isSuccess()) {
                log.warn("【账号{}】获取订单详情失败: orderId={}, error={}", accountId, orderId, result.getErrorMessage());
                return null;
            }

            return result.extractData();
        } catch (Exception e) {
            log.warn("【账号{}】获取订单详情异常: orderId={}", accountId, orderId, e);
            return null;
        }
    }

    @Override
    public String consignDummyDeliveryWithConfig(Long accountId, String xyGoodsId, String orderId) {
        ConsignDeliveryResult result = consignDummyDeliveryWithConfigDetailed(accountId, xyGoodsId, orderId);
        return result != null && result.isSuccess() ? result.getMessage() : null;
    }

    @Override
    public ConsignDeliveryResult consignDummyDeliveryWithConfigDetailed(Long accountId, String xyGoodsId, String orderId) {
        if (accountId == null || xyGoodsId == null || xyGoodsId.isBlank()
                || orderId == null || orderId.isBlank()) {
            return ConsignDeliveryResult.fail("账号ID、商品ID或订单ID不能为空", null);
        }

        try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(accountId, orderId)) {
            XianyuGoodsOrder existingOrder = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
            if (existingOrder != null && Integer.valueOf(1).equals(existingOrder.getState())) {
                return ConsignDeliveryResult.skipped("订单已完成发货");
            }
            if (reconciliationService != null && reconciliationService.hasUncertainWsSend(accountId, orderId)) {
                return ConsignDeliveryResult.skipped("WS 发货 ACK 结果不确定，需人工核对");
            }
            if (isBargainNotReadyForDelivery(existingOrder)) {
                return ConsignDeliveryResult.skipped("拼一刀订单尚未完成免拼或刀成");
            }

            OrderDetailFetcher.OrderDetailInfo detail = orderDetailFetcher.fetch(accountId, xyGoodsId, orderId);
            if (detail == null) {
                String failReason = "获取订单详情失败(可能Cookie过期)，请检查Cookie状态";
                markConsignFailed(existingOrder, accountId, xyGoodsId, orderId, null, null, failReason);
                return ConsignDeliveryResult.fail(failReason, null);
            }

            if (existingOrder != null) {
                orderMapper.updateOrderDetail(existingOrder.getId(), detail.buyerUserName,
                        detail.orderCreateTime, detail.paySuccessTime, detail.consignTime,
                        detail.skuName, detail.goodsTitle, detail.totalPrice, detail.buyNum);
            }

            String orderSkuId = detail.skuId;
            int buyNum = detail.buyNum != null && detail.buyNum > 0 ? detail.buyNum : 1;
            XianyuGoodsAutoDeliveryConfig deliveryConfig = null;
            if (orderSkuId != null && !orderSkuId.isBlank()) {
                deliveryConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdAndSkuId(
                        accountId, xyGoodsId, orderSkuId);
            }
            if (deliveryConfig == null) {
                deliveryConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId);
            }
            if (deliveryConfig == null) {
                String failReason = "商品无发货配置，请先配置自动发货";
                markConsignFailed(existingOrder, accountId, xyGoodsId, orderId, detail, null, failReason);
                return ConsignDeliveryResult.fail(failReason, null);
            }

            int deliveryMode = deliveryConfig.getDeliveryMode() != null ? deliveryConfig.getDeliveryMode() : 1;
            String sId = existingOrder != null ? existingOrder.getSid() : null;
            if (sId == null || sId.isBlank()) {
                sId = orderId;
            }
            String buyerUserName = detail.buyerUserName;
            if ((buyerUserName == null || buyerUserName.isBlank()) && existingOrder != null) {
                buyerUserName = existingOrder.getBuyerUserName();
            }

            DeliveryContext ctx = DeliveryContext.builder()
                    .accountId(accountId)
                    .xyGoodsId(xyGoodsId)
                    .orderId(orderId)
                    .sId(sId)
                    .buyerUserName(buyerUserName)
                    .deliveryConfig(deliveryConfig)
                    .build();

            StringBuilder combinedContent = new StringBuilder();
            for (int i = 0; i < buyNum; i++) {
                String itemContent = deliveryStrategyResolver.resolve(deliveryMode, ctx);
                if (itemContent == null) {
                    String failReason;
                    String partialContent = null;
                    if (i == 0) {
                        failReason = deliveryMode == 1
                                ? "未配置发货内容"
                                : (deliveryMode == 2 ? "卡密库存不足，无可用卡密" : "未知的发货模式: " + deliveryMode);
                    } else {
                        failReason = "卡密库存不足，已扣出部分内容需人工核对补发";
                        partialContent = combinedContent.toString();
                    }
                    log.warn("【账号{}】发货内容解析失败: orderId={}, buyNum={}, resolvedCount={}, reason={}",
                            accountId, orderId, buyNum, i, failReason);
                    markConsignFailed(existingOrder, accountId, xyGoodsId, orderId, detail, partialContent, failReason);
                    return ConsignDeliveryResult.fail(failReason, partialContent);
                }
                if (i > 0) {
                    combinedContent.append('\n');
                }
                combinedContent.append(itemContent);
            }

            String content = combinedContent.toString();
            boolean truncated = content.length() > 200;
            if (truncated) {
                log.warn("【账号{}】虚拟发货内容将按闲鱼200字限制截断: orderId={}, originalLen={}, limitedLen=200",
                        accountId, orderId, content.length());
            }

            List<String> imageUrls = new ArrayList<>();
            String imageUrlStr = deliveryConfig.getAutoDeliveryImageUrl();
            if (imageUrlStr != null && !imageUrlStr.trim().isEmpty()) {
                for (String url : imageUrlStr.split(",")) {
                    String trimmed = url.trim();
                    if (!trimmed.isEmpty()) {
                        imageUrls.add(trimmed);
                    }
                }
            }

            log.info("【账号{}】带配置兜底发货: orderId={}, deliveryMode={}, contentLen={}, imageCount={}, buyNum={}",
                    accountId, orderId, deliveryMode, content.length(), imageUrls.size(), buyNum);
            String result = consignDummyDelivery(accountId, orderId, content, imageUrls);
            if (result != null) {
                if (existingOrder != null) {
                    orderMapper.updateStateContentAndFailReason(existingOrder.getId(), 1, content, null);
                    orderMapper.updateConfirmState(accountId, orderId);
                } else {
                    XianyuGoodsOrder record = buildConsignOrderRecord(accountId, xyGoodsId, orderId, detail, content);
                    orderMapper.insert(record);
                }
                log.info("【账号{}】带配置兜底发货成功: orderId={}", accountId, orderId);
                return ConsignDeliveryResult.ok(result, content, truncated);
            }

            String failReason = "虚拟发货API失败";
            markConsignFailed(existingOrder, accountId, xyGoodsId, orderId, detail, content, failReason);
            return ConsignDeliveryResult.fail(failReason, content);
        }
    }

    private XianyuGoodsOrder buildConsignOrderRecord(Long accountId, String xyGoodsId, String orderId,
                                                     OrderDetailFetcher.OrderDetailInfo detail, String content) {
        XianyuGoodsOrder record = new XianyuGoodsOrder();
        record.setXianyuAccountId(accountId);
        record.setXyGoodsId(xyGoodsId);
        record.setOrderId(orderId);
        record.setPnmId("api_" + orderId);
        record.setBuyerUserName(detail.buyerUserName);
        record.setGoodsTitle(detail.goodsTitle);
        record.setSkuName(detail.skuName);
        record.setOrderCreateTime(detail.orderCreateTime);
        record.setPaySuccessTime(detail.paySuccessTime);
        record.setConsignTime(detail.consignTime);
        record.setTotalPrice(detail.totalPrice);
        record.setBuyNum(detail.buyNum);
        record.setContent(content);
        record.setState(1);
        record.setConfirmState(1);
        return record;
    }

    private void markConsignFailed(XianyuGoodsOrder existingOrder, Long accountId, String xyGoodsId,
                                   String orderId, OrderDetailFetcher.OrderDetailInfo detail,
                                   String content, String failReason) {
        if (existingOrder != null) {
            orderMapper.updateStateContentAndFailReason(existingOrder.getId(), -1, content, failReason);
            return;
        }
        XianyuGoodsOrder record = new XianyuGoodsOrder();
        record.setXianyuAccountId(accountId);
        record.setXyGoodsId(xyGoodsId);
        record.setOrderId(orderId);
        record.setPnmId("api_" + orderId);
        if (detail != null) {
            record.setBuyerUserName(detail.buyerUserName);
            record.setGoodsTitle(detail.goodsTitle);
            record.setSkuName(detail.skuName);
            record.setOrderCreateTime(detail.orderCreateTime);
            record.setPaySuccessTime(detail.paySuccessTime);
            record.setConsignTime(detail.consignTime);
            record.setTotalPrice(detail.totalPrice);
            record.setBuyNum(detail.buyNum);
        }
        record.setContent(content);
        record.setState(-1);
        record.setConfirmState(0);
        record.setFailReason(failReason);
        orderMapper.insert(record);
    }

    private boolean isBargainNotReadyForDelivery(XianyuGoodsOrder existingOrder) {
        if (existingOrder == null || !Integer.valueOf(1).equals(existingOrder.getIsBargain())) {
            return false;
        }
        String stage = existingOrder.getBargainStage();
        return !"free_shipping_succeeded".equals(stage) && !"ready".equals(stage);
    }

    private static final String FREE_SHIPPING_API = "mtop.idle.groupon.activity.seller.freeshipping";
    private static final int FREE_SHIPPING_MAX_ATTEMPTS = 4;
    private static final List<String> FREE_SHIPPING_NO_RETRY_ERRORS = List.of(
            "GROUPON_ACTIVITY_ITEM_CHECK_ERROR",
            "ITEM_NOT_FOUND",
            "ITEM_DELETED",
            "ORDER_NOT_EXIST",
            "BUYER_NOT_EXIST",
            "ORDER_STATUS_ERROR"
    );

    long freeShippingRetryDelayMs = 1500L;

    @Override
    public FreeShippingResult freeShippingBargainOrder(Long accountId, String orderId, String itemId, String buyerId) {
        if (orderId == null || orderId.isBlank()
                || itemId == null || itemId.isBlank()
                || buyerId == null || buyerId.isBlank()) {
            log.warn("【账号{}】免拼发货参数不完整: orderId={}, itemId={}, buyerId={}", accountId, orderId, itemId, buyerId);
            return FreeShippingResult.fail("免拼发货缺少订单ID、商品ID或买家ID");
        }

        long itemIdNum;
        long buyerIdNum;
        try {
            itemIdNum = Long.parseLong(itemId.trim());
        } catch (NumberFormatException e) {
            return FreeShippingResult.fail("免拼发货商品ID不是有效数字: " + itemId);
        }
        try {
            buyerIdNum = Long.parseLong(buyerId.trim());
        } catch (NumberFormatException e) {
            return FreeShippingResult.fail("免拼发货买家ID不是有效数字: " + buyerId);
        }

        String cookieStr = accountService.getCookieByAccountId(accountId);
        if (cookieStr == null || cookieStr.isEmpty()) {
            log.error("【账号{}】未找到Cookie，无法调用免拼接口: orderId={}", accountId, orderId);
            return FreeShippingResult.fail("未找到账号Cookie");
        }

        Map<String, Object> dataMap = new java.util.LinkedHashMap<>();
        dataMap.put("bizOrderId", orderId.trim());
        dataMap.put("itemId", itemIdNum);
        dataMap.put("buyerId", buyerIdNum);

        String lastError = "未知错误";
        for (int attempt = 1; attempt <= FREE_SHIPPING_MAX_ATTEMPTS; attempt++) {
            try {
                log.info("【账号{}】调用拼一刀免拼接口[{}/{}]: orderId={}, itemId={}, buyerId={}",
                        accountId, attempt, FREE_SHIPPING_MAX_ATTEMPTS, orderId, itemIdNum, buyerIdNum);

                XianyuApiCallUtils.ApiCallResult result = xianyuApiCallUtils.callApiWithRetry(
                        accountId,
                        FREE_SHIPPING_API,
                        dataMap,
                        cookieStr
                );

                if (result.isSuccess()) {
                    log.info("【账号{}】✅ 拼一刀免拼发货成功: orderId={}", accountId, orderId);
                    return FreeShippingResult.ok("免拼发货成功");
                }

                String errorMsg = result.getErrorMessage() != null ? result.getErrorMessage() : "未知错误";
                lastError = errorMsg;

                if (errorMsg.contains("ORDER_ALREADY_DELIVERY") || errorMsg.contains("已发货成功")) {
                    log.info("【账号{}】✅ 订单已发货，视为免拼成功: orderId={}, msg={}", accountId, orderId, errorMsg);
                    return FreeShippingResult.alreadyDelivered(errorMsg);
                }

                if (isFreeShippingNoRetryError(errorMsg)) {
                    log.warn("【账号{}】❌ 免拼接口返回不可恢复业务错误，停止重试: orderId={}, error={}", accountId, orderId, errorMsg);
                    return FreeShippingResult.fail(errorMsg);
                }

                if (isGrouponTransientSyncError(errorMsg) && attempt < FREE_SHIPPING_MAX_ATTEMPTS) {
                    log.info("【账号{}】免拼接口遇到团购实例暂未同步({})，等待后重试[{}/{}]: orderId={}",
                            accountId, errorMsg, attempt + 1, FREE_SHIPPING_MAX_ATTEMPTS, orderId);
                    sleepQuietly(freeShippingRetryDelayMs);
                    String latestCookie = accountService.getCookieByAccountId(accountId);
                    if (latestCookie != null && !latestCookie.isEmpty()) {
                        cookieStr = latestCookie;
                    }
                    continue;
                }

                log.error("【账号{}】❌ 拼一刀免拼接口失败: orderId={}, error={}", accountId, orderId, errorMsg);
                return FreeShippingResult.fail(errorMsg);
            } catch (Exception e) {
                lastError = "免拼接口调用异常: " + e.getMessage();
                log.error("【账号{}】调用拼一刀免拼接口异常: orderId={}", accountId, orderId, e);
                return FreeShippingResult.fail(lastError);
            }
        }

        log.error("【账号{}】❌ 拼一刀免拼接口重试耗尽: orderId={}, lastError={}", accountId, orderId, lastError);
        return FreeShippingResult.fail(lastError);
    }

    private boolean isFreeShippingNoRetryError(String errorMsg) {
        String upper = errorMsg.toUpperCase();
        for (String code : FREE_SHIPPING_NO_RETRY_ERRORS) {
            if (upper.contains(code)) {
                return true;
            }
        }
        return false;
    }

    private boolean isGrouponTransientSyncError(String errorMsg) {
        return errorMsg.toUpperCase().contains("GROUPON_INSTANCE_QUERY_ERROR");
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
