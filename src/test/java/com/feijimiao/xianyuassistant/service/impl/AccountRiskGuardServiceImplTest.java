package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuAccountRiskState;
import com.feijimiao.xianyuassistant.enums.RiskLevel;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountRiskStateMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuRiskControlLogMapper;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
class AccountRiskGuardServiceImplTest {

    @Mock private XianyuAccountRiskStateMapper stateMapper;
    @Mock private XianyuRiskControlLogMapper logMapper;
    @Mock private XianyuAccountMapper accountMapper;
    @Mock private EmailNotifyService emailNotifyService;
    @InjectMocks private AccountRiskGuardServiceImpl service;

    @Test
    void successfulRequestsDoNotClearRiskBlockedState() {
        XianyuAccountRiskState blocked = new XianyuAccountRiskState();
        blocked.setXianyuAccountId(1L);
        blocked.setRiskLevel(RiskLevel.RISK_BLOCKED.name());
        blocked.setConsecutiveFailCount(2);
        when(stateMapper.selectAllStates()).thenReturn(List.of(blocked));
        service.loadPersistedStates();

        service.recordSuccess(1L, "INTERACTIVE");

        assertThat(service.isOperationAllowed(1L, "WS_SEND")).isFalse();
        verify(stateMapper).upsert(argThat(state -> RiskLevel.RISK_BLOCKED.name().equals(state.getRiskLevel())));
        verify(emailNotifyService, never()).sendCaptchaRequiredEmail(any(), any(), any());
    }

    @Test
    void captchaMailIsDebouncedForThirtyMinutes() {
        when(stateMapper.selectById(2L)).thenReturn(null);
        XianyuAccount account = new XianyuAccount();
        account.setAccountNote("shop account");
        when(accountMapper.selectById(2L)).thenReturn(account);

        service.recordFailure(2L, "TOKEN_RENEW", "RGV587_ERROR", "需要滑块", null);
        service.recordFailure(2L, "TOKEN_RENEW", "RGV587_ERROR", "需要滑块", null);

        verify(emailNotifyService, times(1)).sendCaptchaRequiredEmail(2L, "shop account", "需要滑块");
        verify(stateMapper, times(2)).upsert(any(XianyuAccountRiskState.class));
    }
}
