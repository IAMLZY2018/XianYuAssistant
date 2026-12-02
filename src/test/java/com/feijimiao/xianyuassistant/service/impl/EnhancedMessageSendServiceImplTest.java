package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.config.WebSocketConfig;
import com.feijimiao.xianyuassistant.enums.WsSendStatus;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.EnhancedMessageSendService;
import com.feijimiao.xianyuassistant.service.WebSocketService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EnhancedMessageSendServiceImplTest {

    @Mock private WebSocketService webSocketService;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private AccountMtopPacer pacer;
    @InjectMocks private EnhancedMessageSendServiceImpl service;

    @Test
    void ackTimeoutIsReturnedWithoutRetry() {
        WebSocketConfig config = new WebSocketConfig();
        config.setMessageRetryAttempts(3);
        config.setMessageRetryDelay(0);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "config", config);
        when(riskGuardService.isOperationAllowed(9L, "WS_SEND")).thenReturn(true);
        when(webSocketService.isConnected(9L)).thenReturn(true);
        when(webSocketService.sendMessageAwaitAck(9L, "chat", "buyer", "secret text"))
                .thenReturn(WsSendStatus.ACK_TIMEOUT);
        when(pacer.acquireSlotAndWait(anyString(), any(AccountMtopPacer.PacingTier.class))).thenReturn(0L);

        var result = service.sendMessageWithRetry(9L, "chat", "buyer", "secret text", false);

        assertThat(result).isEqualTo(EnhancedMessageSendService.MessageSendResult.ACK_TIMEOUT);
        verify(webSocketService).sendMessageAwaitAck(9L, "chat", "buyer", "secret text");
        verify(webSocketService, never()).sendMessage(9L, "chat", "buyer", "secret text");
    }
}
