package com.feijimiao.xianyuassistant.config;

import org.springframework.stereotype.Component;

@Component
public class BrowserFingerprintProvider {

    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36";
    private static final String SEC_CH_UA = "\"Not(A:Brand\";v=\"99\", \"Google Chrome\";v=\"133\", \"Chromium\";v=\"133\"";

    public String getUserAgent() {
        return USER_AGENT;
    }

    public static String userAgent() {
        return USER_AGENT;
    }

    public String getSecChUa() {
        return SEC_CH_UA;
    }

    public static String secChUa() {
        return SEC_CH_UA;
    }

    public String getSecChUaPlatform() {
        return "\"Windows\"";
    }

    public static String secChUaPlatform() {
        return "\"Windows\"";
    }

    public String getAcceptLanguage() {
        return "zh-CN,zh;q=0.9,en;q=0.8";
    }

    public static String acceptLanguage() {
        return "zh-CN,zh;q=0.9,en;q=0.8";
    }
}
