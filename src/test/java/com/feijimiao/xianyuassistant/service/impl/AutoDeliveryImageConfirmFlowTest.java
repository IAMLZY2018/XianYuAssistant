package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.enums.WsSendStatus;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.OrderReconciliationService;
import com.feijimiao.xianyuassistant.service.OrderService;
import com.feijimiao.xianyuassistant.service.SentMessageSaveService;
import com.feijimiao.xianyuassistant.service.WebSocketService;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryStrategyResolver;
import com.feijimiao.xianyuassistant.service.delivery.OrderDetailFetcher;
import com.feijimiao.xianyuassistant.utils.HumanLikeDelayUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AutoDeliveryImageConfirmFlowTest {

    @Mock private XianyuGoodsConfigMapper goodsConfigMapper;
    @Mock private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private WebSocketService webSocketService;
    @Mock private SentMessageSaveService sentMessageSaveService;
    @Mock private EmailNotifyService emailNotifyService;
    @Mock private OrderService orderService;
    @Mock private OrderReconciliationService reconciliationService;
    @Mock private AccountMtopPacer pacer;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private OrderDetailFetcher orderDetailFetcher;
    @Mock private DeliveryStrategyResolver deliveryStrategyResolver;
    @InjectMocks private AutoDeliveryServiceImpl service;

    @Test
    void usesBuyerUserIdInsteadOfConversationIdAsToId() {
        prepareCommonMocks(1, null);
        XianyuGoodsAutoDeliveryConfig config = config(1, 0,
                "http://127.0.0.1/a.png", null);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(config);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(webSocketService.sendImageMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "http://127.0.0.1/a.png", 800, 600)).thenReturn(WsSendStatus.ACK_OK);
        when(webSocketService.sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content")).thenReturn(WsSendStatus.ACK_OK);

        service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                "order-1", "buyer", false);

        verify(webSocketService).sendImageMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "http://127.0.0.1/a.png", 800, 600);
        verify(webSocketService).sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content");
    }

    @Test
    void sendsEachConfiguredImageOnceBeforeAllTexts() {
        prepareCommonMocks(3, null);
        XianyuGoodsAutoDeliveryConfig config = config(1, 0,
                "http://127.0.0.1/a.png,http://127.0.0.1/b.png", null);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(config);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(webSocketService.sendImageMessageAwaitAck(eq(3L), eq("conversation-1"),
                eq("buyer-user-1"), anyString(), eq(800), eq(600))).thenReturn(WsSendStatus.ACK_OK);
        when(webSocketService.sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content")).thenReturn(WsSendStatus.ACK_OK);

        service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                "order-1", "buyer", false);

        InOrder inOrder = inOrder(webSocketService);
        inOrder.verify(webSocketService).sendImageMessageAwaitAck(3L, "conversation-1",
                "buyer-user-1", "http://127.0.0.1/a.png", 800, 600);
        inOrder.verify(webSocketService).sendImageMessageAwaitAck(3L, "conversation-1",
                "buyer-user-1", "http://127.0.0.1/b.png", 800, 600);
        inOrder.verify(webSocketService, times(3)).sendMessageAwaitAck(3L, "conversation-1",
                "buyer-user-1", "delivery-content");
        verify(webSocketService, times(2)).sendImageMessageAwaitAck(eq(3L), eq("conversation-1"),
                eq("buyer-user-1"), anyString(), eq(800), eq(600));
    }

    @ParameterizedTest
    @EnumSource(value = WsSendStatus.class, names = {"ACK_FAIL", "ACK_TIMEOUT"})
    void imageFailureDoesNotBlockTextDeliveryOrAutoConfirmation(WsSendStatus imageStatus) {
        prepareCommonMocks(1, null);
        XianyuGoodsAutoDeliveryConfig config = config(1, 1,
                "http://127.0.0.1/a.png", null);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(config);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(webSocketService.sendImageMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "http://127.0.0.1/a.png", 800, 600)).thenReturn(imageStatus);
        when(webSocketService.sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content")).thenReturn(WsSendStatus.ACK_OK);
        prepareAutoConfirmSuccess();

        try (MockedStatic<HumanLikeDelayUtils> ignored = mockStatic(HumanLikeDelayUtils.class)) {
            service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                    "order-1", "buyer", false);
        }

        verify(webSocketService).sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content");
        verify(orderMapper).updateStateContentAndFailReason(eq(11L), eq(1),
                eq("delivery-content"), isNull());
        verify(orderMapper, never()).updateStateContentAndFailReason(eq(11L), eq(-1), any(), any());
        verify(reconciliationService, never()).recordUncertainWsSend(anyLong(), anyString(), anyString());
        verify(emailNotifyService, never()).sendAutoDeliveryFailEmail(any(), anyString(), anyString(), anyString());
        verify(orderService).confirmShipment(3L, "order-1");
        verify(orderMapper).updateConfirmState(3L, "order-1");
    }

    @Test
    void nullConfirmationResultDoesNotMarkConfirmedAndCreatesReconciliation() {
        prepareCommonMocks(1, null);
        XianyuGoodsAutoDeliveryConfig config = config(1, 1, null, null);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(config);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(webSocketService.sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content")).thenReturn(WsSendStatus.ACK_OK);
        when(riskGuardService.isOperationAllowed(3L, "ORDER_CONFIRM")).thenReturn(true);
        when(orderService.confirmShipment(3L, "order-1")).thenReturn(null);
        installSynchronousExecutor();

        try (MockedStatic<HumanLikeDelayUtils> ignored = mockStatic(HumanLikeDelayUtils.class)) {
            service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                    "order-1", "buyer", false);
        }

        verify(orderMapper, never()).updateConfirmState(anyLong(), anyString());
        verify(reconciliationService).recordPendingReconciliation(3L, "order-1",
                "confirm_shipment_only", "自动确认发货接口返回失败");
    }

    @Test
    void skuRowSwitchIsUsedWhenBaseRowIsDisabled() {
        prepareCommonMocks(1, "sku-1");
        XianyuGoodsAutoDeliveryConfig baseConfig = config(1, 0, null, null);
        XianyuGoodsAutoDeliveryConfig skuConfig = config(1, 1, null, "sku-1");
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(baseConfig);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdAndSkuId(3L, "goods", "sku-1"))
                .thenReturn(skuConfig);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(webSocketService.sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1",
                "delivery-content")).thenReturn(WsSendStatus.ACK_OK);
        prepareAutoConfirmSuccess();

        try (MockedStatic<HumanLikeDelayUtils> ignored = mockStatic(HumanLikeDelayUtils.class)) {
            service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                    "order-1", "buyer", false);
        }

        verify(orderService).confirmShipment(3L, "order-1");
        verify(orderMapper).updateConfirmState(3L, "order-1");
    }

    @Test
    void autoConfirmSwitchPrefersBaseRowAndFallsBackToSkuRow() {
        AutoDeliveryServiceImpl target = new AutoDeliveryServiceImpl();
        XianyuGoodsAutoDeliveryConfig enabled = config(1, 1, null, null);
        XianyuGoodsAutoDeliveryConfig disabled = config(1, 0, null, "sku-1");
        XianyuGoodsAutoDeliveryConfig skuEnabled = config(1, 1, null, "sku-1");

        Boolean baseEnabledWins = ReflectionTestUtils.invokeMethod(
                target, "isAutoConfirmShipmentEnabled", enabled, disabled);
        Boolean legacySkuFallback = ReflectionTestUtils.invokeMethod(
                target, "isAutoConfirmShipmentEnabled", disabled, skuEnabled);
        Boolean missingBaseFallback = ReflectionTestUtils.invokeMethod(
                target, "isAutoConfirmShipmentEnabled", null, skuEnabled);
        Boolean bothDisabled = ReflectionTestUtils.invokeMethod(
                target, "isAutoConfirmShipmentEnabled", disabled,
                config(1, 0, null, "sku-1"));

        assertThat(baseEnabledWins).isTrue();
        assertThat(legacySkuFallback).isTrue();
        assertThat(missingBaseFallback).isTrue();
        assertThat(bothDisabled).isFalse();
    }

    @Test
    void dummyDeliverySuccessMarksConfirmedWithoutSecondConfirmCall() {
        prepareCommonMocks(1, null);
        XianyuGoodsAutoDeliveryConfig config = config(1, 1, null, null);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(config);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(webSocketService.isConnected(3L)).thenReturn(false);
        when(orderService.consignDummyDelivery(eq(3L), eq("order-1"), eq("delivery-content"), anyList()))
                .thenReturn("虚拟发货成功");

        service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                "order-1", "buyer", false);

        verify(orderMapper, times(1)).updateConfirmState(3L, "order-1");
        verify(orderService, never()).confirmShipment(anyLong(), anyString());
        verify(orderMapper).updateStateContentAndFailReason(eq(11L), eq(1),
                eq("delivery-content"), isNull());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void ackTimeoutFailureReasonMatchesDeliveryMode(int deliveryMode) {
        prepareCommonMocks(1, null);
        XianyuGoodsAutoDeliveryConfig config = config(deliveryMode, 0, null, null);
        String content = deliveryMode == 2 ? "card-content" : "text-content";
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(config);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "order-1"))
                .thenReturn(order(0, "order-1", "buyer-user-1"));
        when(deliveryStrategyResolver.resolve(eq(deliveryMode), any())).thenReturn(content);
        when(webSocketService.sendMessageAwaitAck(3L, "conversation-1", "buyer-user-1", content))
                .thenReturn(WsSendStatus.ACK_TIMEOUT);

        service.executeDelivery(11L, 3L, "goods", "conversation-1@goofish",
                "order-1", "buyer", false);

        ArgumentCaptor<String> failReason = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> reconciliationReason = ArgumentCaptor.forClass(String.class);
        verify(orderMapper).updateStateContentAndFailReason(eq(11L), eq(-1), isNull(), failReason.capture());
        verify(reconciliationService).recordUncertainWsSend(eq(3L), eq("order-1"),
                reconciliationReason.capture());

        String expectedFailReason = deliveryMode == 2
                ? "卡密发货 ACK 超时，需人工核对；系统不会重发卡密"
                : "发货消息 ACK 超时，需人工核对是否已送达；系统已暂停自动重发";
        String expectedReconciliationReason = deliveryMode == 2
                ? expectedFailReason
                : "自动发货消息 ACK 超时";
        assertThat(failReason.getValue()).isEqualTo(expectedFailReason);
        assertThat(reconciliationReason.getValue()).isEqualTo(expectedReconciliationReason);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "file:///etc/passwd",
            "http://localhost/a.png",
            "http://127.0.0.1/a.png",
            "http://10.1.2.3/a.png",
            "http://172.16.0.1/a.png",
            "http://192.168.1.1/a.png",
            "http://169.254.1.1/a.png",
            "http://[::1]/a.png"
    })
    void imageDimensionLookupRejectsNonHttpAndInternalHosts(String imageUrl) {
        int[] dimensions = ReflectionTestUtils.invokeMethod(
                new AutoDeliveryServiceImpl(), "resolveImageDimensions", imageUrl);

        assertThat(dimensions).containsExactly(800, 600);
    }

    private void prepareCommonMocks(int buyNum, String skuId) {
        XianyuGoodsConfig goodsConfig = new XianyuGoodsConfig();
        goodsConfig.setXianyuAutoDeliveryOn(1);
        when(goodsConfigMapper.selectByAccountAndGoodsId(3L, "goods")).thenReturn(goodsConfig);

        OrderDetailFetcher.OrderDetailInfo detail = new OrderDetailFetcher.OrderDetailInfo();
        detail.buyNum = buyNum;
        detail.skuId = skuId;
        when(orderDetailFetcher.fetch(3L, "goods", "order-1")).thenReturn(detail);

        when(deliveryStrategyResolver.resolve(eq(1), any())).thenReturn("delivery-content");
        when(webSocketService.isConnected(3L)).thenReturn(true);
        when(reconciliationService.hasUncertainWsSend(3L, "order-1")).thenReturn(false);
        when(pacer.acquireSlotAndWait(anyString(), any(AccountMtopPacer.PacingTier.class))).thenReturn(0L);
    }

    private void prepareAutoConfirmSuccess() {
        when(riskGuardService.isOperationAllowed(3L, "ORDER_CONFIRM")).thenReturn(true);
        when(orderService.confirmShipment(3L, "order-1")).thenReturn("确认发货成功");
        installSynchronousExecutor();
    }

    private void installSynchronousExecutor() {
        ReflectionTestUtils.setField(service, "taskExecutor", (Executor) Runnable::run);
    }

    private XianyuGoodsAutoDeliveryConfig config(int deliveryMode, Integer autoConfirm,
                                                String imageUrl, String skuId) {
        XianyuGoodsAutoDeliveryConfig config = new XianyuGoodsAutoDeliveryConfig();
        config.setXianyuAccountId(3L);
        config.setXyGoodsId("goods");
        config.setSkuId(skuId);
        config.setDeliveryMode(deliveryMode);
        config.setAutoConfirmShipment(autoConfirm);
        config.setAutoDeliveryImageUrl(imageUrl);
        return config;
    }

    private XianyuGoodsOrder order(int state, String orderId, String buyerUserId) {
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setId(11L);
        order.setState(state);
        order.setConfirmState(0);
        order.setOrderId(orderId);
        order.setBuyerUserId(buyerUserId);
        return order;
    }
}
