package com.feijimiao.xianyuassistant.utils;

import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.CookieRefreshService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class XianyuApiCallUtilsTest {

    @Mock private CookieRefreshService cookieRefreshService;
    @Mock private AccountService accountService;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private AccountMtopPacer accountMtopPacer;
    @InjectMocks private XianyuApiCallUtils apiCallUtils;

    @Test
    void retryAfterCookieRefreshKeepsHeadersAndQueryParameters() {
        Long accountId = 7L;
        String apiName = "mtop.idle.test";
        Map<String, Object> body = Map.of("key", "value");
        Map<String, String> extraHeaders = Map.of("X-Trace", "trace-value");
        Map<String, String> extraQuery = Map.of("scene", "unit-test");
        var expired = new XianyuApiUtils.ApiCallResultWithHeaders(
                "{\"ret\":[\"FAIL_SYS_TOKEN_EXOIRED::expired\"]}", null);
        var success = new XianyuApiUtils.ApiCallResultWithHeaders(
                "{\"ret\":[\"SUCCESS::ok\"]}", null);

        when(riskGuardService.isOperationAllowed(accountId, "INTERACTIVE")).thenReturn(true);
        when(cookieRefreshService.refreshCookie(accountId)).thenReturn(true);
        when(accountService.getCookieByAccountId(accountId)).thenReturn("unb=12345678901; _m_h5_tk=new-token");
        when(accountMtopPacer.acquireSlotAndWait(anyString(), any(AccountMtopPacer.PacingTier.class))).thenReturn(0L);

        try (MockedStatic<XianyuApiUtils> apiUtils = mockStatic(XianyuApiUtils.class)) {
            apiUtils.when(() -> XianyuApiUtils.callApiWithHeaders(apiName, body, "unb=old-cookie",
                    null, null, extraHeaders, extraQuery)).thenReturn(expired);
            apiUtils.when(() -> XianyuApiUtils.callApiWithHeaders(apiName, body,
                    "unb=12345678901; _m_h5_tk=new-token", null, null, extraHeaders, extraQuery))
                    .thenReturn(success);

            XianyuApiCallUtils.ApiCallResult result = apiCallUtils.callApiWithRetry(accountId, apiName,
                    body, "unb=old-cookie", extraHeaders, extraQuery);

            assertThat(result.isSuccess()).isTrue();
            apiUtils.verify(() -> XianyuApiUtils.callApiWithHeaders(apiName, body, "unb=old-cookie",
                    null, null, extraHeaders, extraQuery), times(1));
            apiUtils.verify(() -> XianyuApiUtils.callApiWithHeaders(apiName, body,
                    "unb=12345678901; _m_h5_tk=new-token", null, null, extraHeaders, extraQuery), times(1));
        }

        verify(riskGuardService).recordSuccess(accountId, "INTERACTIVE");
    }
}
