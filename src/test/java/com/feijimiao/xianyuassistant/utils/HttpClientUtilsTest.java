package com.feijimiao.xianyuassistant.utils;

import okhttp3.Headers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import static org.assertj.core.api.Assertions.assertThat;

class HttpClientUtilsTest {

    @Test
    void sharedClientHasBoundedTimeoutsAndPool() {
        var client = HttpClientUtils.sharedClient();

        assertThat(client.connectTimeoutMillis()).isEqualTo(15_000);
        assertThat(client.readTimeoutMillis()).isEqualTo(30_000);
        assertThat(client.writeTimeoutMillis()).isEqualTo(15_000);
        assertThat(client.connectionPool()).isNotNull();
    }

    @Test
    void preservesRepeatedSetCookieHeaders() {
        Headers headers = new Headers.Builder()
                .add("Set-Cookie", "first=one; Path=/")
                .add("Set-Cookie", "second=two; Path=/")
                .build();

        HttpHeaders converted = HttpClientUtils.toSpringHeaders(headers);

        assertThat(converted.get("Set-Cookie")).containsExactly(
                "first=one; Path=/", "second=two; Path=/");
        HttpClientUtils.HttpResponseResult result = new HttpClientUtils.HttpResponseResult();
        result.setHeaders(converted);
        assertThat(result.getHeaderValues("Set-Cookie")).containsExactly(
                "first=one; Path=/", "second=two; Path=/");
    }

    @Test
    void rejectsUntrustedAndLocalUrls() {
        assertThat(HttpClientUtils.validateUrl("http://h5api.m.goofish.com/api")).isNull();
        assertThat(HttpClientUtils.validateUrl("https://127.0.0.1/admin")).isNull();
        assertThat(HttpClientUtils.validateUrl("https://example.com/" )).isNull();
        assertThat(HttpClientUtils.validateUrl("https://h5api.m.goofish.com/h5/api/1.0/" )).isNotNull();
    }
}
