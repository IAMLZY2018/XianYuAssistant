package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiDeliverySchedulerTest {

    private static final Long ACCOUNT_ID = 1L;
    private static final String ORDER_ID = "order-1";
    private static final String ITEM_ID = "goods-1";

    @Mock private WebSocketService webSocketService;
    @Mock private OrderService orderService;
    @Mock private PendingOrderPollService pendingOrderPollService;
    @Mock private XianyuAccountMapper accountMapper;
    @Mock private XianyuGoodsConfigMapper goodsConfigMapper;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private AccountMtopPacer accountMtopPacer;
    @Mock private OrderReconciliationService reconciliationService;
    @Mock private EmailNotifyService emailNotifyService;
    @Spy @InjectMocks private ApiDeliveryScheduler scheduler;

    @Test
    void successfulDeliveryDoesNotOverwriteContent() {
        prepareAccount(false);
        preparePendingOrder();
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, ITEM_ID, ORDER_ID))
                .thenReturn(OrderService.ConsignDeliveryResult.ok(
                        "虚拟发货成功", "real-content", false));
        stubDelays();

        scheduler.scheduledApiDelivery();

        verify(orderService).consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, ITEM_ID, ORDER_ID);
        verify(orderMapper, never()).updateStateAndContent(anyLong(), anyInt(), anyString());
        verify(scheduler).staggerAccounts();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void terminalStatesAreSkipped(int state) {
        prepareAccount(false);
        preparePendingOrder();
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(state));
        doNothing().when(scheduler).staggerAccounts();

        scheduler.scheduledApiDelivery();

        verify(orderService, never()).consignDummyDeliveryWithConfigDetailed(
                anyLong(), anyString(), anyString());
        verify(orderService, never()).consignDummyDeliveryWithConfig(
                anyLong(), anyString(), anyString());
    }

    @Test
    void failureSendsAlertEmail() {
        prepareAccount(false);
        preparePendingOrder();
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, ITEM_ID, ORDER_ID))
                .thenReturn(OrderService.ConsignDeliveryResult.fail("虚拟发货API失败", "content"));
        stubDelays();

        scheduler.scheduledApiDelivery();

        verify(emailNotifyService).sendAutoDeliveryFailEmail(
                null, ITEM_ID, ORDER_ID, "虚拟发货API失败");
    }

    @Test
    void truncatedSuccessSendsAlertEmail() {
        prepareAccount(false);
        preparePendingOrder();
        when(orderMapper.selectByAccountIdAndOrderId(ACCOUNT_ID, ORDER_ID))
                .thenReturn(existingOrder(0));
        when(reconciliationService.hasUncertainWsSend(ACCOUNT_ID, ORDER_ID)).thenReturn(false);
        when(orderService.consignDummyDeliveryWithConfigDetailed(ACCOUNT_ID, ITEM_ID, ORDER_ID))
                .thenReturn(OrderService.ConsignDeliveryResult.ok(
                        "虚拟发货成功", "truncated-content", true));
        stubDelays();

        scheduler.scheduledApiDelivery();

        verify(emailNotifyService).sendAutoDeliveryFailEmail(
                null,
                ITEM_ID,
                ORDER_ID,
                "API兜底发货成功但内容超过闲鱼200字限制已截断，请登录后台核对完整内容并联系买家补发");
    }

    @Test
    void connectedAccountDoesNotPollOrStagger() {
        prepareAccount(true);

        scheduler.scheduledApiDelivery();

        verify(orderService, never()).queryPendingOrders(anyLong());
        verify(scheduler, never()).staggerAccounts();
    }

    private void prepareAccount(boolean connected) {
        XianyuAccount account = new XianyuAccount();
        account.setId(ACCOUNT_ID);
        account.setStatus(1);
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(riskGuardService.isOperationAllowed(ACCOUNT_ID, "ORDER_POLL")).thenReturn(true);
        when(webSocketService.isConnected(ACCOUNT_ID)).thenReturn(connected);
    }

    private void preparePendingOrder() {
        when(orderService.queryPendingOrders(ACCOUNT_ID)).thenReturn(List.of(pendingOrder(ORDER_ID, ITEM_ID)));
        XianyuGoodsConfig config = new XianyuGoodsConfig();
        config.setXyGoodsId(ITEM_ID);
        config.setXianyuAutoDeliveryOn(1);
        when(goodsConfigMapper.selectByAccountId(ACCOUNT_ID)).thenReturn(List.of(config));
    }

    private void stubDelays() {
        doReturn(0).when(scheduler).firstDeliveryDelaySeconds();
        doNothing().when(scheduler).staggerAccounts();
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

    private XianyuGoodsOrder existingOrder(int state) {
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setId(10L);
        order.setState(state);
        return order;
    }
}
