package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageData;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageReceivedEvent;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.lister.ChatMessageEventAutoDeliveryListener;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsInfoMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.AutoDeliveryService;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.OrderService;
import com.feijimiao.xianyuassistant.utils.XianyuApiCallUtils;
import com.feijimiao.xianyuassistant.websocket.handler.SyncMessageHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BargainFreeShippingTest {

    @Mock private AccountService accountService;
    @Mock private XianyuApiCallUtils xianyuApiCallUtils;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;
    @Mock private XianyuGoodsInfoMapper goodsInfoMapper;
    @Mock private XianyuGoodsConfigMapper goodsConfigMapper;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private EmailNotifyService emailNotifyService;
    @Mock private OrderService orderServiceMock;
    @Mock private AutoDeliveryService autoDeliveryServiceMock;

    @InjectMocks private OrderServiceImpl orderService;
    @InjectMocks private AutoDeliveryServiceImpl autoDeliveryService;
    @InjectMocks private ChatMessageEventAutoDeliveryListener listener;

    @Test
    void freeShippingSendsExactMtopTypesAndHandlesTransientSyncRetry() {
        orderService.freeShippingRetryDelayMs = 0L;
        when(accountService.getCookieByAccountId(1L)).thenReturn("_m_h5_tk=abc_123; unb=99");
        when(xianyuApiCallUtils.callApiWithRetry(
                eq(1L),
                eq("mtop.idle.groupon.activity.seller.freeshipping"),
                anyMap(),
                anyString()))
                .thenReturn(new XianyuApiCallUtils.ApiCallResult(false, "{}", "GROUPON_INSTANCE_QUERY_ERROR::同步中", false))
                .thenReturn(new XianyuApiCallUtils.ApiCallResult(true, "{\"ret\":[\"SUCCESS::调用成功\"]}", null, false));

        OrderService.FreeShippingResult result = orderService.freeShippingBargainOrder(
                1L, "4502258607179022847", "8899001122", "123456789");

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isAlreadyDelivered()).isFalse();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(xianyuApiCallUtils, times(2)).callApiWithRetry(
                eq(1L),
                eq("mtop.idle.groupon.activity.seller.freeshipping"),
                payloadCaptor.capture(),
                anyString());

        Map<String, Object> payload = payloadCaptor.getValue();
        assertThat(payload.get("bizOrderId")).isEqualTo("4502258607179022847");
        assertThat(payload.get("itemId")).isInstanceOf(Long.class).isEqualTo(8899001122L);
        assertThat(payload.get("buyerId")).isInstanceOf(Long.class).isEqualTo(123456789L);
    }

    @Test
    void freeShippingTreatsAlreadyDeliveredAsSuccessAndStopsOnIrrecoverableError() {
        orderService.freeShippingRetryDelayMs = 0L;
        when(accountService.getCookieByAccountId(1L)).thenReturn("_m_h5_tk=abc_123");
        when(xianyuApiCallUtils.callApiWithRetry(
                eq(1L),
                eq("mtop.idle.groupon.activity.seller.freeshipping"),
                anyMap(),
                anyString()))
                .thenReturn(new XianyuApiCallUtils.ApiCallResult(false, "{}", "ORDER_ALREADY_DELIVERY::已发货成功", false))
                .thenReturn(new XianyuApiCallUtils.ApiCallResult(false, "{}", "GROUPON_ACTIVITY_ITEM_CHECK_ERROR::商品失效", false));

        OrderService.FreeShippingResult already = orderService.freeShippingBargainOrder(1L, "1001", "2002", "3003");
        assertThat(already.isSuccess()).isTrue();
        assertThat(already.isAlreadyDelivered()).isTrue();

        OrderService.FreeShippingResult failed = orderService.freeShippingBargainOrder(1L, "1002", "2002", "3003");
        assertThat(failed.isSuccess()).isFalse();
        assertThat(failed.getErrorMessage()).contains("GROUPON_ACTIVITY_ITEM_CHECK_ERROR");
        verify(xianyuApiCallUtils, times(2)).callApiWithRetry(anyLong(), anyString(), anyMap(), anyString());
    }

    @Test
    void freeShippingRejectsNonNumericIdsBeforeNetworkCall() {
        OrderService.FreeShippingResult result = orderService.freeShippingBargainOrder(1L, "1001", "not-a-number", "3003");
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorMessage()).contains("商品ID不是有效数字");
        verifyNoInteractions(xianyuApiCallUtils);
    }

    @Test
    void executeBargainFreeShippingRunsOnceAndDoesNotShipCard() {
        XianyuGoodsOrder pending = new XianyuGoodsOrder();
        pending.setId(77L);
        pending.setState(0);
        pending.setIsBargain(1);
        pending.setBargainStage("pending");

        XianyuGoodsOrder succeeded = new XianyuGoodsOrder();
        succeeded.setId(77L);
        succeeded.setState(0);
        succeeded.setIsBargain(1);
        succeeded.setBargainStage("free_shipping_succeeded");

        when(orderMapper.selectByAccountIdAndOrderId(2L, "bargain-order-1"))
                .thenReturn(pending)
                .thenReturn(succeeded);
        when(riskGuardService.isOperationAllowed(2L, "ORDER_CONFIRM")).thenReturn(true);
        when(orderServiceMock.freeShippingBargainOrder(2L, "bargain-order-1", "9001", "5001"))
                .thenReturn(OrderService.FreeShippingResult.ok("免拼发货成功"));

        autoDeliveryService.executeBargainFreeShipping(77L, 2L, "9001", "bargain-order-1", "5001");
        autoDeliveryService.executeBargainFreeShipping(77L, 2L, "9001", "bargain-order-1", "5001");

        verify(orderServiceMock, times(1)).freeShippingBargainOrder(2L, "bargain-order-1", "9001", "5001");
        verify(orderServiceMock, never()).confirmShipment(anyLong(), anyString());
        verify(orderMapper).updateBargainStage(77L, 1, "free_shipping_running", null);
        verify(orderMapper).updateBargainStage(77L, 1, "free_shipping_succeeded", null);
    }

    @Test
    void listenerHandlesBargainPendingAndReadyStagesSeparately() {
        XianyuGoodsInfo goodsInfo = new XianyuGoodsInfo();
        goodsInfo.setId(10L);
        when(goodsInfoMapper.selectOne(any())).thenReturn(goodsInfo);

        XianyuGoodsAutoDeliveryConfig deliveryConfig = new XianyuGoodsAutoDeliveryConfig();
        deliveryConfig.setAutoBargainFreeShipping(1);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(5L, "8888")).thenReturn(deliveryConfig);

        XianyuGoodsConfig goodsConfig = new XianyuGoodsConfig();
        goodsConfig.setXianyuAutoDeliveryOn(1);
        when(goodsConfigMapper.selectByAccountAndGoodsId(5L, "8888")).thenReturn(goodsConfig);

        XianyuGoodsOrder existingOrder = new XianyuGoodsOrder();
        existingOrder.setId(99L);
        existingOrder.setIsBargain(1);
        existingOrder.setBargainStage("free_shipping_succeeded");

        when(orderMapper.selectByAccountIdAndOrderId(5L, "order-99"))
                .thenReturn(null)
                .thenReturn(existingOrder);
        when(orderMapper.insert(any(XianyuGoodsOrder.class))).thenAnswer(invocation -> {
            XianyuGoodsOrder rec = invocation.getArgument(0);
            rec.setId(99L);
            return 1;
        });

        // Stage 1: 我已小刀，待刀成 -> 只调用免拼，绝不调用 executeDelivery
        ChatMessageData pendingMsg = new ChatMessageData();
        pendingMsg.setXianyuAccountId(5L);
        pendingMsg.setPnmId("pnm-1");
        pendingMsg.setSId("chat-1@goofish");
        pendingMsg.setXyGoodsId("8888");
        pendingMsg.setOrderId("order-99");
        pendingMsg.setSenderUserId("7777");
        pendingMsg.setCardTitle("我已小刀，待刀成");
        pendingMsg.setSystemMessage(true);

        listener.handleChatMessageReceived(new ChatMessageReceivedEvent(this, pendingMsg));

        verify(autoDeliveryServiceMock, times(1)).executeBargainFreeShipping(99L, 5L, "8888", "order-99", "7777");
        verify(autoDeliveryServiceMock, never()).executeDelivery(any(), any(), any(), any(), any(), any(), anyBoolean());

        // Stage 2: 我已成功小刀，待发货 -> 复用已有订单记录并触发正式发卡
        ChatMessageData readyMsg = new ChatMessageData();
        readyMsg.setXianyuAccountId(5L);
        readyMsg.setPnmId("pnm-2");
        readyMsg.setSId("chat-1@goofish");
        readyMsg.setXyGoodsId("8888");
        readyMsg.setOrderId("order-99");
        readyMsg.setSenderUserId("7777");
        readyMsg.setSenderUserName("buyerA");
        readyMsg.setCardTitle("我已成功小刀，待发货");
        readyMsg.setSystemMessage(true);

        listener.handleChatMessageReceived(new ChatMessageReceivedEvent(this, readyMsg));

        verify(orderMapper, times(1)).markBargainReady(99L, "chat-1@goofish", "7777", "buyerA", "ready");
        verify(autoDeliveryServiceMock, times(1)).executeDelivery(99L, 5L, "8888", "chat-1@goofish", "order-99", "buyerA", true);
    }

    @Test
    void listenerIgnoresBuyerRoleAndPlainTextSpoofing() {
        ChatMessageData buyerCopy = new ChatMessageData();
        buyerCopy.setXianyuAccountId(5L);
        buyerCopy.setPnmId("pnm-buyer");
        buyerCopy.setSId("chat-1@goofish");
        buyerCopy.setXyGoodsId("8888");
        buyerCopy.setOrderId("order-buyer");
        buyerCopy.setCardTitle("我已成功小刀，待发货");
        buyerCopy.setSystemMessage(true);
        buyerCopy.setOrderRole("buyer");

        listener.handleChatMessageReceived(new ChatMessageReceivedEvent(this, buyerCopy));

        ChatMessageData spoofedText = new ChatMessageData();
        spoofedText.setXianyuAccountId(5L);
        spoofedText.setPnmId("pnm-spoof");
        spoofedText.setSId("chat-1@goofish");
        spoofedText.setXyGoodsId("8888");
        spoofedText.setOrderId("order-spoof");
        spoofedText.setCardTitle("我已小刀，待刀成");
        spoofedText.setSystemMessage(false);

        listener.handleChatMessageReceived(new ChatMessageReceivedEvent(this, spoofedText));

        verifyNoInteractions(autoDeliveryServiceMock);
    }

    @Test
    void syncMessageHandlerExtractsBargainCardSignalsAndMainTargetUrlOrderId() throws Exception {
        SyncMessageHandler handler = new SyncMessageHandler();
        var method = SyncMessageHandler.class.getDeclaredMethod("populateTradeSignals", ChatMessageData.class, String.class);
        method.setAccessible(true);

        String pendingJson = """
                {
                  "1": {
                    "7": 1,
                    "6": {
                      "3": {
                        "5": "{\\"dxCard\\":{\\"item\\":{\\"main\\":{\\"targetUrl\\":\\"fleamarket://order_detail?id=4502258607179022847&role=seller\\",\\"exContent\\":{\\"title\\":\\"我已小刀，待刀成\\"}}}}}"
                      }
                    },
                    "10": {
                      "reminderContent": "[卡片消息]",
                      "reminderUrl": "fleamarket://message_chat?itemId=8888&peerUserId=7777"
                    }
                  }
                }
                """;

        ChatMessageData data = new ChatMessageData();
        method.invoke(handler, data, pendingJson);

        assertThat(data.getCardTitle()).isEqualTo("我已小刀，待刀成");
        assertThat(data.getOrderId()).isEqualTo("4502258607179022847");
        assertThat(data.getSystemMessage()).isTrue();
        assertThat(data.getOrderRole()).isEqualTo("seller");
        assertThat(data.getSenderUserId()).isEqualTo("7777");
    }
}
