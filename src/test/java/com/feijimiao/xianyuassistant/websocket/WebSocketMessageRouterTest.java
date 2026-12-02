package com.feijimiao.xianyuassistant.websocket;

import com.feijimiao.xianyuassistant.service.WebSocketService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class WebSocketMessageRouterTest {

    @Test
    void responseCode200CallsInterfaceCallbackWithoutClassCastException() {
        AtomicReference<Object[]> callbackArguments = new AtomicReference<>();
        WebSocketService webSocketService = (WebSocketService) Proxy.newProxyInstance(
                WebSocketService.class.getClassLoader(),
                new Class<?>[]{WebSocketService.class},
                (proxy, method, args) -> {
                    if ("completePendingResponse".equals(method.getName())) {
                        callbackArguments.set(args);
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    return null;
                });

        WebSocketMessageRouter router = new WebSocketMessageRouter();
        ReflectionTestUtils.setField(router, "webSocketService", webSocketService);

        Map<String, Object> headers = new HashMap<>();
        headers.put("mid", "mid-200");
        Map<String, Object> response = new HashMap<>();
        response.put("code", 200);
        response.put("headers", headers);

        assertThatCode(() -> router.route("42", response)).doesNotThrowAnyException();
        assertThat(callbackArguments.get()).containsExactly(42L, "mid-200", 200);
    }
}
