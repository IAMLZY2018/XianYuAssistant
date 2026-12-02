package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.OrderReconciliationService;
import com.feijimiao.xianyuassistant.service.OrderService;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryContext;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryStrategyResolver;
import com.feijimiao.xianyuassistant.service.delivery.OrderDetailFetcher;
import com.feijimiao.xianyuassistant.utils.XianyuApiCallUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceImplConsignConfigTest {

    private static final Long ACCOUNT_ID = 1L;
    private static final String GOODS_ID = "goods-1";
    private static final String ORDER_ID = "order-1";

    @Mock private AccountService accountService;
    @Mock private XianyuApiCallUtils xianyuApiCallUtils;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;
    @Mock private DeliveryStrategyResolver deliveryStrategyResolver;
    @Mock private OrderDetailFetcher orderDetailFetcher;
    @Mock private OrderReconciliationService reconciliationService;
    @Spy @InjectMocks private OrderServiceImpl orderService;

    @Test
    void usesSkuConfigAndBuyNumWhenOrderHasMultipleItems() {
        XianyuGoodsOrder existing = existingOrder(11L, 0);
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID)).thenReturn(existing);
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        OrderDetailFetcher.OrderDetailInfo detail = detail("sku-1", 2);
        when(orderDetailFetcher.fetch(ACCOUNT_ID, GOODS_ID, ORDER_ID)).thenReturn(detail);
        XianyuGoodsAutoDeliveryConfig skuConfig = config(2, "sku-1");
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdAndSkuId(
                ACCOUNT_ID, GOODS_ID, "sku-1")).thenReturn(skuConfig);
        when(deliveryStrategyResolver.resolve(eq(2), any(DeliveryContext.class)))
                .thenReturn("kami-1", "kami-2");
        doReturn("虚拟发货成功").when(orderService).consignDummyDelivery(
                eq(ACCOUNT_ID), eq(ORDER_ID), eq("kami-1\nkami-2"), anyList());

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isTruncated()).isFalse();
        assertThat(result.getContent()).isEqualTo("kami-1\nkami-2");
        verify(orderMapper).updateOrderDetail(11L, "buyer", "create-time", "pay-time",
                "consign-time", "sku-name", "goods-title", "99.00", 2);
        verify(deliveryStrategyResolver, times(2)).resolve(eq(2), any(DeliveryContext.class));
        verify(autoDeliveryConfigMapper, never()).findByAccountIdAndGoodsIdNoSku(ACCOUNT_ID, GOODS_ID);
        verify(orderMapper).updateStateContentAndFailReason(11L, 1, "kami-1\nkami-2", null);
        verify(orderMapper).updateConfirmState(ACCOUNT_ID, ORDER_ID);
        verify(orderService).consignDummyDelivery(
                ACCOUNT_ID, ORDER_ID, "kami-1\nkami-2", java.util.List.of());
    }

    @Test
    void fallsBackToNoSkuConfigWhenSkuConfigIsMissing() {
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(12L, 0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderDetailFetcher.fetch(ACCOUNT_ID, GOODS_ID, ORDER_ID)).thenReturn(detail("sku-missing", 1));
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(ACCOUNT_ID, GOODS_ID))
                .thenReturn(config(1, null));
        when(deliveryStrategyResolver.resolve(eq(1), any(DeliveryContext.class)))
                .thenReturn("base-content");
        doReturn("虚拟发货成功").when(orderService).consignDummyDelivery(
                eq(ACCOUNT_ID), eq(ORDER_ID), eq("base-content"), anyList());

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getContent()).isEqualTo("base-content");
        verify(autoDeliveryConfigMapper).findByAccountIdAndGoodsIdAndSkuId(
                ACCOUNT_ID, GOODS_ID, "sku-missing");
        verify(autoDeliveryConfigMapper).findByAccountIdAndGoodsIdNoSku(ACCOUNT_ID, GOODS_ID);
        verify(orderMapper).updateStateContentAndFailReason(12L, 1, "base-content", null);
    }

    @Test
    void marksTruncatedButPersistsFullContent() {
        String fullContent = "A".repeat(205);
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(13L, 0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderDetailFetcher.fetch(ACCOUNT_ID, GOODS_ID, ORDER_ID)).thenReturn(detail(null, 1));
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(ACCOUNT_ID, GOODS_ID))
                .thenReturn(config(1, null));
        when(deliveryStrategyResolver.resolve(eq(1), any(DeliveryContext.class)))
                .thenReturn(fullContent);
        doReturn("虚拟发货成功").when(orderService).consignDummyDelivery(
                eq(ACCOUNT_ID), eq(ORDER_ID), eq(fullContent), anyList());

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isTruncated()).isTrue();
        assertThat(result.getContent()).isEqualTo(fullContent);
        verify(orderMapper).updateStateContentAndFailReason(13L, 1, fullContent, null);
        verify(orderService).consignDummyDelivery(ACCOUNT_ID, ORDER_ID, fullContent, java.util.List.of());
    }

    @Test
    void detailFetchFailureMarksOrderFailedWithoutCallingApi() {
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(14L, 0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderDetailFetcher.fetch(ACCOUNT_ID, GOODS_ID, ORDER_ID)).thenReturn(null);

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isSkipped()).isFalse();
        assertThat(result.getFailReason()).isEqualTo("获取订单详情失败(可能Cookie过期)，请检查Cookie状态");
        verify(orderMapper).updateStateContentAndFailReason(
                14L, -1, null, "获取订单详情失败(可能Cookie过期)，请检查Cookie状态");
        verify(orderService, never()).consignDummyDelivery(anyLong(), anyString(), any(), anyList());
    }

    @Test
    void partialKamiShortageKeepsAlreadyResolvedContent() {
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(15L, 0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderDetailFetcher.fetch(ACCOUNT_ID, GOODS_ID, ORDER_ID)).thenReturn(detail(null, 2));
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(ACCOUNT_ID, GOODS_ID))
                .thenReturn(config(2, null));
        when(deliveryStrategyResolver.resolve(eq(2), any(DeliveryContext.class)))
                .thenReturn("kami-1", null);

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isSkipped()).isFalse();
        assertThat(result.getContent()).isEqualTo("kami-1");
        assertThat(result.getFailReason()).isEqualTo("卡密库存不足，已扣出部分内容需人工核对补发");
        verify(orderMapper).updateStateContentAndFailReason(
                15L, -1, "kami-1", "卡密库存不足，已扣出部分内容需人工核对补发");
        verify(orderService, never()).consignDummyDelivery(anyLong(), anyString(), any(), anyList());
    }

    @Test
    void alreadyDeliveredOrderIsSkippedWithoutFetchingDetail() {
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(16L, 1));

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSkipped()).isTrue();
        assertThat(result.getFailReason()).isEqualTo("订单已完成发货");
        verify(orderDetailFetcher, never()).fetch(anyLong(), anyString(), anyString());
        verify(orderService, never()).consignDummyDelivery(anyLong(), anyString(), any(), anyList());
    }

    @Test
    void uncertainWsSendIsSkippedWithoutFetchingDetail() {
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(17L, 0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(true);

        OrderService.ConsignDeliveryResult result =
                orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, GOODS_ID, ORDER_ID);

        assertThat(result.isSkipped()).isTrue();
        assertThat(result.getFailReason()).isEqualTo("WS 发货 ACK 结果不确定，需人工核对");
        verify(orderDetailFetcher, never()).fetch(anyLong(), anyString(), anyString());
        verify(orderService, never()).consignDummyDelivery(anyLong(), anyString(), any(), anyList());
    }

    private XianyuGoodsOrder existingOrder(Long id, int state) {
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setId(id);
        order.setXianyuAccountId(ACCOUNT_ID);
        order.setXyGoodsId(GOODS_ID);
        order.setOrderId(ORDER_ID);
        order.setState(state);
        return order;
    }

    private XianyuGoodsAutoDeliveryConfig config(int deliveryMode, String skuId) {
        XianyuGoodsAutoDeliveryConfig config = new XianyuGoodsAutoDeliveryConfig();
        config.setXianyuAccountId(ACCOUNT_ID);
        config.setXyGoodsId(GOODS_ID);
        config.setSkuId(skuId);
        config.setDeliveryMode(deliveryMode);
        return config;
    }

    private OrderDetailFetcher.OrderDetailInfo detail(String skuId, int buyNum) {
        OrderDetailFetcher.OrderDetailInfo detail = new OrderDetailFetcher.OrderDetailInfo();
        detail.skuId = skuId;
        detail.skuName = "sku-name";
        detail.buyerUserName = "buyer";
        detail.orderCreateTime = "create-time";
        detail.paySuccessTime = "pay-time";
        detail.consignTime = "consign-time";
        detail.goodsTitle = "goods-title";
        detail.totalPrice = "99.00";
        detail.buyNum = buyNum;
        return detail;
    }
}
