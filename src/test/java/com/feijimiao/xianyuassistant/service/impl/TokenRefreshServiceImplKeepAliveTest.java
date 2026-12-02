package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.config.PlaywrightManager;
import com.feijimiao.xianyuassistant.config.WebSocketConfig;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.CookieRefreshService;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.OperationLogService;
import com.feijimiao.xianyuassistant.service.WebSocketTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TokenRefreshServiceImplKeepAliveTest {

    @Mock private XianyuAccountMapper accountMapper;
    @Mock private XianyuCookieMapper cookieMapper;
    @Mock private WebSocketTokenService webSocketTokenService;
    @Mock private OperationLogService operationLogService;
    @Mock private CookieRefreshService cookieRefreshService;
    @Mock private WebSocketConfig webSocketConfig;
    @Mock private PlaywrightManager playwrightManager;
    @Mock private EmailNotifyService emailNotifyService;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private AccountMtopPacer accountMtopPacer;

    private TokenRefreshServiceImpl service;

    @BeforeEach
    void setUp() {
        service = spy(new TokenRefreshServiceImpl());
        ReflectionTestUtils.setField(service, "accountMapper", accountMapper);
        ReflectionTestUtils.setField(service, "cookieMapper", cookieMapper);
        ReflectionTestUtils.setField(service, "webSocketTokenService", webSocketTokenService);
        ReflectionTestUtils.setField(service, "operationLogService", operationLogService);
        ReflectionTestUtils.setField(service, "cookieRefreshService", cookieRefreshService);
        ReflectionTestUtils.setField(service, "webSocketConfig", webSocketConfig);
        ReflectionTestUtils.setField(service, "playwrightManager", playwrightManager);
        ReflectionTestUtils.setField(service, "emailNotifyService", emailNotifyService);
        ReflectionTestUtils.setField(service, "riskGuardService", riskGuardService);
        ReflectionTestUtils.setField(service, "accountMtopPacer", accountMtopPacer);
    }

    @Test
    void successfulKeepAliveDoesNotWriteDuplicateOperationLog() {
        XianyuAccount account = new XianyuAccount();
        account.setId(1L);
        account.setStatus(1);
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(riskGuardService.isOperationAllowed(1L, "SESSION_RENEWAL")).thenReturn(true);
        when(cookieRefreshService.checkLoginStatus(1L)).thenReturn(true);
        when(webSocketConfig.getCredentialRefreshMinMinutes()).thenReturn(15);
        when(webSocketConfig.getCredentialRefreshMaxMinutes()).thenReturn(20);
        doReturn(false).when(service).refreshMh5tkToken(1L);

        service.scheduledCookieKeepAlive();

        verify(cookieRefreshService).checkLoginStatus(1L);
        verifyNoInteractions(operationLogService);
    }
}
