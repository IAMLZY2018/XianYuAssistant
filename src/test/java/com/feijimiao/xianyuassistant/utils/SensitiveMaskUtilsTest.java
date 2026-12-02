package com.feijimiao.xianyuassistant.utils;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SensitiveMaskUtilsTest {

    @Test
    void masksNullAndShortSecretValues() {
        assertThat(SensitiveMaskUtils.maskCookie(null)).isEqualTo("***");
        assertThat(SensitiveMaskUtils.maskCookie("short")).isEqualTo("***");
        assertThat(SensitiveMaskUtils.maskToken(null)).isEqualTo("***");
        assertThat(SensitiveMaskUtils.maskToken("1234567890")).isEqualTo("***");
    }

    @Test
    void masksCookieAndTokenValuesButKeepsCookieNames() {
        String masked = SensitiveMaskUtils.maskCookie("unb=123456789012; _m_h5_tk=abcdefghijklmnopqrstuvwxyz");

        assertThat(masked).contains("unb=12****12", "_m_h5_tk=ab****yz");
        assertThat(masked).doesNotContain("123456789012", "abcdefghijklmnopqrstuvwxyz");
    }

    @Test
    void masksSensitiveAssignmentsInTextAndHeaders() {
        String maskedText = SensitiveMaskUtils.maskText("accessToken=secret-value _m_h5_tk: 'another-secret'");
        Map<String, String> maskedHeaders = SensitiveMaskUtils.maskHeaders(Map.of(
                "Cookie", "unb=secret-cookie-value",
                "Authorization", "Bearer secret-token-value",
                "X-Debug", "access_token=header-secret"
        ));

        assertThat(maskedText).doesNotContain("secret-value", "another-secret");
        assertThat(maskedHeaders.get("Cookie")).isEqualTo("[REDACTED]");
        assertThat(maskedHeaders.get("Authorization")).isEqualTo("[REDACTED]");
        assertThat(maskedHeaders.get("X-Debug")).doesNotContain("header-secret");
    }
}
