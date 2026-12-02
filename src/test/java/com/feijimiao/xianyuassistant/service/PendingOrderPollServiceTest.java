package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PendingOrderPollServiceTest {

    private static final Long ACCOUNT_ID = 1L;

    @Mock private OrderService orderService;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private AccountMtopPacer accountMtopPacer;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private OrderReconciliationService reconciliationService;
    @Mock private XianyuGoodsConfigMapper goodsConfigMapper;
    @Spy @InjectMocks private PendingOrderPollService pendingOrderPollService;

    @Test
    void onlyProcessesGoodsWithAutoDeliveryEnabledAndSyncsFirst() {
        List<Map<String, Object>> pendingOrders = List.of(
                pendingOrder("order-on", "goods-on"),
                pendingOrder("order-off", "goods-off"));
        prepareBase(pendingOrders);
        when(goodsConfigMapper.selectByAccountId(ACCOUNT_ID)).thenReturn(List.of(
                goodsConfig("goods-on", 1),
                goodsConfig("goods-off", 0)));
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, "order-on"))
                .thenReturn(existingOrder(21L, 0, null));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, "order-on")).thenReturn(false);
        when(orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, "goods-on", "order-on"))
                .thenReturn(OrderService.ConsignDeliveryResult.ok("虚拟发货成功", "content", false));

        int delivered = pendingOrderPollService.deliverPendingOrders(ACCOUNT_ID);

        assertThat(delivered).isEqualTo(1);
        InOrder sequence = inOrder(pendingOrderPollService, goodsConfigMapper);
        sequence.verify(pendingOrderPollService).syncOrdersToDb(eq(ACCOUNT_ID), anyList());
        sequence.verify(goodsConfigMapper).selectByAccountId(ACCOUNT_ID);
        verify(orderService).consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, "goods-on", "order-on");
        verify(orderService, never()).consignDummyDeliveryWithConfigDetailed(
                ACCOUNT_ID, "goods-off", "order-off");
    }

    @Test
    void emptyItemIdIsSkippedWithoutSendingBlankContent() {
        prepareBase(List.of(pendingOrder("order-1", null)));
        when(goodsConfigMapper.selectByAccountId(ACCOUNT_ID))
                .thenReturn(List.of(goodsConfig("goods-1", 1)));

        int delivered = pendingOrderPollService.deliverPendingOrders(ACCOUNT_ID);

        assertThat(delivered).isZero();
        verify(orderService, never()).consignDummyDeliveryWithConfigDetailed(
                anyLong(), anyString(), anyString());
        verify(orderService, never()).consignDummyDelivery(
                eq(ACCOUNT_ID), eq("order-1"), isNull(), isNull());
    }

    @Test
    void successfulDeliveryDoesNotOverwriteStoredContent() {
        prepareBase(List.of(pendingOrder("order-1", "goods-1")));
        when(goodsConfigMapper.selectByAccountId(ACCOUNT_ID))
                .thenReturn(List.of(goodsConfig("goods-1", 1)));
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, "order-1"))
                .thenReturn(existingOrder(22L, 0, null));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, "order-1")).thenReturn(false);
        when(orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, "goods-1", "order-1"))
                .thenReturn(OrderService.ConsignDeliveryResult.ok(
                        "虚拟发货成功", "real-content", false));

        int delivered = pendingOrderPollService.deliverPendingOrders(ACCOUNT_ID);

        assertThat(delivered).isEqualTo(1);
        verify(orderMapper, never()).updateStateAndContent(anyLong(), anyInt(), anyString());
        verify(orderMapper, never()).insert(any(XianyuGoodsOrder.class));
    }

    @Test
    void pendingBargainOrderIsSkipped() {
        prepareBase(List.of(pendingOrder("order-1", "goods-1")));
        when(goodsConfigMapper.selectByAccountId(ACCOUNT_ID))
                .thenReturn(List.of(goodsConfig("goods-1", 1)));
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, "order-1"))
                .thenReturn(existingOrder(23L, 0, "pending"));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, "order-1")).thenReturn(false);

        int delivered = pendingOrderPollService.deliverPendingOrders(ACCOUNT_ID);

        assertThat(delivered).isZero();
        verify(orderService, never()).consignDummyDeliveryWithConfigDetailed(
                anyLong(), anyString(), anyString());
    }

    private void prepareBase(List<Map<String, Object>> pendingOrders) {
        when(riskGuardService.isOperationAllowed(ACCOUNT_ID, "ORDER_POLL")).thenReturn(true);
        when(orderService.queryPendingOrders(ACCOUNT_ID)).thenReturn(pendingOrders);
        doNothing().when(pendingOrderPollService).syncOrdersToDb(eq(ACCOUNT_ID), anyList());
    }

    private Map<String, Object> pendingOrder(String orderId, String itemId) {
        Map<String, Object> commonData = new HashMap<>();
        commonData.put("orderId", orderId);
        commonData.put("itemId", itemId);
        commonData.put("orderStatus", "待发货");
        Map<String, Object> order = new HashMap<>();
        order.put("commonData", commonData);
        return order;
    }

    private XianyuGoodsConfig goodsConfig(String goodsId, int autoDeliveryOn) {
        XianyuGoodsConfig config = new XianyuGoodsConfig();
        config.setXyGoodsId(goodsId);
        config.setXianyuAutoDeliveryOn(autoDeliveryOn);
        return config;
    }

    private XianyuGoodsOrder existingOrder(Long id, int state, String bargainStage) {
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setId(id);
        order.setState(state);
        if (bargainStage != null) {
            order.setIsBargain(1);
            order.setBargainStage(bargainStage);
        }
        return order;
    }
}
