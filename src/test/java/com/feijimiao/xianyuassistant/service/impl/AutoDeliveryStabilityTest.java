package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.enums.WsSendStatus;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoReplyRecordMapper;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AutoDeliveryStabilityTest {

    @Mock private XianyuGoodsConfigMapper goodsConfigMapper;
    @Mock private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private XianyuGoodsAutoReplyRecordMapper autoReplyRecordMapper;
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
    void concurrentDeliveryForSameOrderSendsOnlyOnce() throws Exception {
        prepareCommonMocks();
        AtomicReference<XianyuGoodsOrder> state = new AtomicReference<>(order(0));
        when(orderMapper.selectByAccountIdAndOrderId(3L, "same-order")).thenAnswer(invocation -> state.get());
        when(orderMapper.updateStateContentAndFailReason(eq(11L), eq(1), anyString(), isNull()))
                .thenAnswer(invocation -> {
                    state.set(order(1));
                    return 1;
                });
        when(webSocketService.sendMessageAwaitAck(3L, "buyer", "buyer", "delivery-content"))
                .thenAnswer(invocation -> {
                    Thread.sleep(100);
                    return WsSendStatus.ACK_OK;
                });

        ExecutorService callers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            for (int i = 0; i < 2; i++) {
                callers.submit(() -> {
                    ready.countDown();
                    start.await();
                    service.executeDelivery(11L, 3L, "goods", "buyer@goofish", "same-order", "buyer", false);
                    return null;
                });
            }
            assertThat(ready.await(2, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            callers.shutdown();
            assertThat(callers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            callers.shutdownNow();
        }

        verify(webSocketService, times(1)).sendMessageAwaitAck(3L, "buyer", "buyer", "delivery-content");
        verify(orderMapper, times(1)).updateStateContentAndFailReason(eq(11L), eq(1), anyString(), isNull());
    }

    @Test
    void ackTimeoutCreatesManualReconciliationAndNeverRetriesCardMessage() {
        prepareCommonMocks();
        XianyuGoodsOrder record = order(0);
        when(orderMapper.selectByAccountIdAndOrderId(3L, "uncertain-order")).thenReturn(record);
        when(webSocketService.sendMessageAwaitAck(3L, "buyer", "buyer", "delivery-content"))
                .thenReturn(WsSendStatus.ACK_TIMEOUT);
        when(reconciliationService.hasUncertainWsSend(3L, "uncertain-order"))
                .thenReturn(false, true);

        service.executeDelivery(11L, 3L, "goods", "buyer@goofish", "uncertain-order", "buyer", false);
        service.executeDelivery(11L, 3L, "goods", "buyer@goofish", "uncertain-order", "buyer", false);

        verify(webSocketService, times(1)).sendMessageAwaitAck(3L, "buyer", "buyer", "delivery-content");
        verify(reconciliationService).recordUncertainWsSend(3L, "uncertain-order", "自动发货消息 ACK 超时");
        verify(orderMapper).updateStateContentAndFailReason(eq(11L), eq(-1), isNull(), contains("ACK 超时"));
    }

    private void prepareCommonMocks() {
        XianyuGoodsConfig goodsConfig = new XianyuGoodsConfig();
        goodsConfig.setXianyuAutoDeliveryOn(1);
        when(goodsConfigMapper.selectByAccountAndGoodsId(3L, "goods")).thenReturn(goodsConfig);

        OrderDetailFetcher.OrderDetailInfo detail = new OrderDetailFetcher.OrderDetailInfo();
        detail.buyNum = 1;
        when(orderDetailFetcher.fetch(eq(3L), eq("goods"), anyString())).thenReturn(detail);

        XianyuGoodsAutoDeliveryConfig deliveryConfig = new XianyuGoodsAutoDeliveryConfig();
        deliveryConfig.setDeliveryMode(1);
        when(autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(3L, "goods")).thenReturn(deliveryConfig);
        when(deliveryStrategyResolver.resolve(eq(1), any())).thenReturn("delivery-content");
        when(webSocketService.isConnected(3L)).thenReturn(true);
        when(reconciliationService.hasUncertainWsSend(eq(3L), anyString())).thenReturn(false);
        when(pacer.acquireSlotAndWait(anyString(), any(AccountMtopPacer.PacingTier.class))).thenReturn(0L);
    }

    private XianyuGoodsOrder order(int state) {
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setId(11L);
        order.setState(state);
        order.setConfirmState(0);
        return order;
    }
}
