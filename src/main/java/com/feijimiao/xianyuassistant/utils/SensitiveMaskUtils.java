package com.feijimiao.xianyuassistant.utils;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class SensitiveMaskUtils {

    private static final Pattern COOKIE_VALUE = Pattern.compile("(?i)([\\\"']?(?:cookie|set-cookie|_m_h5_tk(?:_enc)?|accessToken|access_token|authorization)[\\\"']?\\s*[:=]\\s*[\\\"']?)([^\\\"'&,}\\s]+(?:;\\s*[^\\\"'&,}\\s]+)*)");

    private SensitiveMaskUtils() {
    }

    public static String maskCookie(String cookie) {
        if (cookie == null || cookie.length() <= 10) {
            return "***";
        }
        StringBuilder masked = new StringBuilder();
        for (String part : cookie.split(";\\s*")) {
            int separator = part.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            if (masked.length() > 0) {
                masked.append("; ");
            }
            masked.append(part, 0, separator).append("=").append(maskToken(part.substring(separator + 1)));
        }
        return masked.toString();
    }

    public static String maskToken(String token) {
        if (token == null || token.length() <= 10) {
            return "***";
        }
        return token.substring(0, 2) + "****" + token.substring(token.length() - 2);
    }

    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return COOKIE_VALUE.matcher(text).replaceAll("$1[REDACTED]");
    }

    public static Map<String, String> maskHeaders(Map<String, String> headers) {
        Map<String, String> masked = new LinkedHashMap<>();
        if (headers == null) {
            return masked;
        }
        headers.forEach((name, value) -> {
            String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT);
            if (normalized.contains("cookie") || normalized.contains("authorization")
                    || normalized.contains("token")) {
                masked.put(name, "[REDACTED]");
            } else {
                masked.put(name, maskText(value));
            }
        });
        return masked;
    }
}
