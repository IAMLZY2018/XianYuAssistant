package com.feijimiao.xianyuassistant.service;

import java.util.List;
import java.util.Map;

/**
 * 订单服务接口
 */
public interface OrderService {
    
    /**
     * 确认发货
     * 
     * @param accountId 账号ID
     * @param orderId 订单ID
     * @return 操作结果
     */
    String confirmShipment(Long accountId, String orderId);
    
    /**
     * 调用闲鱼API确认发货
     * 
     * @param accountId 账号ID
     * @param orderId 订单ID
     * @return 操作结果
     */
    String confirmShipmentToXianyu(Long accountId, String orderId);

    String consignDummyDelivery(Long accountId, String orderId, String tradeText, List<String> imageUrls);

    String consignDummyDeliveryWithConfig(Long accountId, String xyGoodsId, String orderId);

    /**
     * 获取订单详情
     *
     * @param accountId 账号ID
     * @param orderId 订单ID
     * @return 订单详情JSON
     */
    String getOrderDetail(Long accountId, String orderId);

    String getOrderDetailFromLocal(Long accountId, String orderId);

    List<Map<String, Object>> queryPendingOrders(Long accountId);

    Map<String, Object> getOrderDetailMap(Long accountId, String orderId);

    /**
     * 调用闲鱼拼一刀/二人小刀免拼发货接口（mtop.idle.groupon.activity.seller.freeshipping）
     *
     * @param accountId 账号ID
     * @param orderId   订单ID（字符串）
     * @param itemId    商品ID（数字字符串）
     * @param buyerId   买家ID（数字字符串）
     * @return 免拼调用结果
     */
    FreeShippingResult freeShippingBargainOrder(Long accountId, String orderId, String itemId, String buyerId);

    /**
     * 免拼发货调用结果
     */
    class FreeShippingResult {
        private final boolean success;
        private final boolean alreadyDelivered;
        private final String message;
        private final String errorMessage;

        public FreeShippingResult(boolean success, boolean alreadyDelivered, String message, String errorMessage) {
            this.success = success;
            this.alreadyDelivered = alreadyDelivered;
            this.message = message;
            this.errorMessage = errorMessage;
        }

        public static FreeShippingResult ok(String message) {
            return new FreeShippingResult(true, false, message, null);
        }

        public static FreeShippingResult alreadyDelivered(String message) {
            return new FreeShippingResult(true, true, message, null);
        }

        public static FreeShippingResult fail(String errorMessage) {
            return new FreeShippingResult(false, false, null, errorMessage);
        }

        public boolean isSuccess() {
            return success;
        }

        public boolean isAlreadyDelivered() {
            return alreadyDelivered;
        }

        public String getMessage() {
            return message;
        }

        public String getErrorMessage() {
            return errorMessage;
        }
    }
}
