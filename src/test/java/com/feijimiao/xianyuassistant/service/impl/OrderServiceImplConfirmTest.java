package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.utils.XianyuApiCallUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceImplConfirmTest {

    private static final String CONFIRM_API = "mtop.taobao.idle.logistic.consign.dummy";
    private static final String CONSIGN_API = "mtop.taobao.idle.logistics.merchant.consign.dummy";

    @Mock private AccountService accountService;
    @Mock private XianyuApiCallUtils xianyuApiCallUtils;
    @InjectMocks private OrderServiceImpl orderService;

    @Test
    void tokenExpiredConfirmReturnsNull() {
        stubCookie();
        when(xianyuApiCallUtils.callApiWithRetry(eq(9L), eq(CONFIRM_API), anyMap(), anyString()))
                .thenReturn(result(false, null, "FAIL_SYS_TOKEN_EXOIRED", true));

        assertThat(orderService.confirmShipmentToXianyu(9L, "order-1")).isNull();
    }

    @Test
    void tokenExpiredConsignReturnsNull() {
        stubCookie();
        when(xianyuApiCallUtils.callApiWithRetry(eq(9L), eq(CONSIGN_API), anyMap(), anyString(), anyMap()))
                .thenReturn(result(false, null, "FAIL_SYS_TOKEN_EXPIRED", true));

        assertThat(orderService.consignDummyDelivery(9L, "order-1", "content", List.of()))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORDER_ALREADY_DELIVERY", "已发货成功"})
    void alreadyDeliveredIsTreatedAsSuccess(String errorMessage) {
        stubCookie();
        when(xianyuApiCallUtils.callApiWithRetry(eq(9L), eq(CONFIRM_API), anyMap(), anyString()))
                .thenReturn(result(false, null, errorMessage, false));

        assertThat(orderService.confirmShipmentToXianyu(9L, "order-1"))
                .isEqualTo("确认发货成功(已发货)");
    }

    @Test
    void successReturnsNonNullAndUsesListPicList() {
        stubCookie();
        when(xianyuApiCallUtils.callApiWithRetry(eq(9L), eq(CONFIRM_API), anyMap(), anyString()))
                .thenReturn(result(true, "{\"data\":{}}", null, false));

        assertThat(orderService.confirmShipmentToXianyu(9L, "order-1"))
                .isEqualTo("确认发货成功");

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(xianyuApiCallUtils).callApiWithRetry(
                eq(9L), eq(CONFIRM_API), captor.capture(), anyString());
        assertThat(captor.getValue().get("picList")).isInstanceOf(List.class);
    }

    @Test
    void consignSuccessReturnsNonNull() {
        stubCookie();
        when(xianyuApiCallUtils.callApiWithRetry(eq(9L), eq(CONSIGN_API), anyMap(), anyString(), anyMap()))
                .thenReturn(result(true, "{\"data\":{}}", null, false));

        assertThat(orderService.consignDummyDelivery(9L, "order-1", "content", List.of()))
                .isEqualTo("虚拟发货成功");
    }

    @Test
    void consignAlreadyDeliveredIsTreatedAsSuccess() {
        stubCookie();
        when(xianyuApiCallUtils.callApiWithRetry(eq(9L), eq(CONSIGN_API), anyMap(), anyString(), anyMap()))
                .thenReturn(result(false, null, "ORDER_ALREADY_DELIVERY", false));

        assertThat(orderService.consignDummyDelivery(9L, "order-1", "content", List.of()))
                .isEqualTo("虚拟发货成功(已发货)");
    }

    private void stubCookie() {
        when(accountService.getCookieByAccountId(9L)).thenReturn("unb=123456; _m_h5_tk=fake-token");
    }

    private XianyuApiCallUtils.ApiCallResult result(boolean success, String response,
                                                    String errorMessage, boolean tokenExpired) {
        return new XianyuApiCallUtils.ApiCallResult(success, response, errorMessage, tokenExpired);
    }
}
