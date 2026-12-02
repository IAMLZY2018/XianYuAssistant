package com.feijimiao.xianyuassistant.utils;

import okhttp3.ConnectionPool;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.http.HttpHeaders;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 共享 OkHttp 客户端，统一超时设置并保留响应中的多值 Cookie。
 */
public final class HttpClientUtils {

    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .connectionPool(new ConnectionPool(16, 5, TimeUnit.MINUTES))
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    private HttpClientUtils() {
    }

    public static String post(String url, Map<String, String> headers, Map<String, String> body) {
        HttpUrl validatedUrl = validateUrl(url);
        if (validatedUrl == null) {
            return null;
        }
        Request request = new Request.Builder()
                .url(validatedUrl)
                .headers(buildHeaders(headers))
                .post(buildForm(body))
                .build();
        try (Response response = HTTP_CLIENT.newCall(request).execute()) {
            return response.body() == null ? null : response.body().string();
        } catch (Exception e) {
            return null;
        }
    }

    public static HttpResponseResult postWithHeaders(String url, Map<String, String> headers,
                                                      Map<String, String> body) {
        HttpUrl validatedUrl = validateUrl(url);
        if (validatedUrl == null) {
            return null;
        }
        Request request = new Request.Builder()
                .url(validatedUrl)
                .headers(buildHeaders(headers))
                .post(buildForm(body))
                .build();
        try (Response response = HTTP_CLIENT.newCall(request).execute()) {
            HttpResponseResult result = new HttpResponseResult();
            result.setBody(response.body() == null ? null : response.body().string());
            result.setStatusCode(response.code());
            result.setHeaders(toSpringHeaders(response.headers()));
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    public static String get(String url, Map<String, String> headers) {
        HttpUrl validatedUrl = validateUrl(url);
        if (validatedUrl == null) {
            return null;
        }
        Request request = new Request.Builder()
                .url(validatedUrl)
                .headers(buildHeaders(headers))
                .get()
                .build();
        try (Response response = HTTP_CLIENT.newCall(request).execute()) {
            return response.body() == null ? null : response.body().string();
        } catch (Exception e) {
            return null;
        }
    }

    static HttpUrl validateUrl(String value) {
        if (value == null) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || !isTrustedHost(uri.getHost())) {
                return null;
            }
            return HttpUrl.get(uri.toURL());
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isTrustedHost(String host) {
        String normalized = host.toLowerCase(java.util.Locale.ROOT);
        return normalized.equals("goofish.com") || normalized.endsWith(".goofish.com")
                || normalized.equals("taobao.com") || normalized.endsWith(".taobao.com");
    }

    static HttpHeaders toSpringHeaders(Headers headers) {
        HttpHeaders responseHeaders = new HttpHeaders();
        headers.toMultimap().forEach((name, values) -> responseHeaders.put(name, List.copyOf(values)));
        return responseHeaders;
    }

    static OkHttpClient sharedClient() {
        return HTTP_CLIENT;
    }

    private static okhttp3.Headers buildHeaders(Map<String, String> headers) {
        okhttp3.Headers.Builder builder = new okhttp3.Headers.Builder();
        if (headers != null) {
            headers.forEach((name, value) -> {
                if (name != null && value != null) {
                    builder.add(name, value);
                }
            });
        }
        return builder.build();
    }

    private static FormBody buildForm(Map<String, String> fields) {
        FormBody.Builder builder = new FormBody.Builder();
        if (fields != null) {
            fields.forEach((name, value) -> {
                if (name != null && value != null) {
                    builder.add(name, value);
                }
            });
        }
        return builder.build();
    }

    public static class HttpResponseResult {
        private String body;
        private int statusCode;
        private HttpHeaders headers;

        public String getBody() { return body; }
        public void setBody(String body) { this.body = body; }
        public int getStatusCode() { return statusCode; }
        public void setStatusCode(int statusCode) { this.statusCode = statusCode; }
        public HttpHeaders getHeaders() { return headers; }
        public void setHeaders(HttpHeaders headers) { this.headers = headers; }

        public List<String> getHeaderValues(String headerName) {
            if (headers == null) {
                return List.of();
            }
            List<String> values = headers.get(headerName);
            return values == null ? List.of() : values;
        }
    }
}
