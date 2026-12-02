package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.entity.XianyuOrderReconciliation;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuOrderReconciliationMapper;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.OrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderReconciliationServiceTest {

    @Mock private XianyuOrderReconciliationMapper reconciliationMapper;
    @Mock private XianyuGoodsOrderMapper orderMapper;
    @Mock private OrderService orderService;
    @Mock private AccountMtopPacer pacer;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private EmailNotifyService emailNotifyService;
    @InjectMocks private OrderReconciliationServiceImpl service;

    @Test
    void retriesOnlyIdempotentConfirmationAndSynchronizesLocalState() {
        XianyuOrderReconciliation uncertain = item(10L, "ws-order", "uncertain_ws_send", "manual_required");
        XianyuOrderReconciliation confirmation = item(11L, "confirm-order", "confirm_shipment_only", "pending");
        when(reconciliationMapper.selectPendingConfirmations(100)).thenReturn(List.of(uncertain, confirmation));
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setConfirmState(0);
        when(orderMapper.selectByAccountIdAndOrderId(5L, "confirm-order")).thenReturn(order);
        when(riskGuardService.isOperationAllowed(5L, "ORDER_CONFIRM")).thenReturn(true);
        when(pacer.acquireSlotAndWait(anyString(), any(AccountMtopPacer.PacingTier.class))).thenReturn(0L);
        when(orderService.confirmShipment(5L, "confirm-order")).thenReturn("ok");

        service.runReconciliationScan();

        verify(orderService, never()).confirmShipment(5L, "ws-order");
        verify(orderService).confirmShipment(5L, "confirm-order");
        verify(orderMapper).updateConfirmState(5L, "confirm-order");
        verify(reconciliationMapper).markResolved(11L, "补偿确认发货成功");
        verify(reconciliationMapper, never()).markResolved(eq(10L), anyString());
    }

    @Test
    void resolvesAlreadyConfirmedOrderWithoutAnotherRemoteCall() {
        XianyuOrderReconciliation confirmation = item(12L, "already-confirmed", "confirm_shipment_only", "pending");
        when(reconciliationMapper.selectPendingConfirmations(100)).thenReturn(List.of(confirmation));
        XianyuGoodsOrder order = new XianyuGoodsOrder();
        order.setConfirmState(1);
        when(orderMapper.selectByAccountIdAndOrderId(5L, "already-confirmed")).thenReturn(order);

        service.runReconciliationScan();

        verify(orderService, never()).confirmShipment(any(), any());
        verify(reconciliationMapper).markResolved(12L, "本地确认状态已完成");
    }

    @Test
    void uncertainWsSendAlertUsesProvidedDeliveryModeReason() {
        String reason = "卡密发货 ACK 超时，需人工核对；系统不会重发卡密";

        service.recordUncertainWsSend(5L, "ws-order", reason);

        verify(emailNotifyService).sendAutoDeliveryFailEmail(null, null, "ws-order", reason);
    }

    private XianyuOrderReconciliation item(Long id, String orderId, String kind, String status) {
        XianyuOrderReconciliation item = new XianyuOrderReconciliation();
        item.setId(id);
        item.setXianyuAccountId(5L);
        item.setOrderId(orderId);
        item.setKind(kind);
        item.setStatus(status);
        item.setAttemptCount(0);
        return item;
    }
}
