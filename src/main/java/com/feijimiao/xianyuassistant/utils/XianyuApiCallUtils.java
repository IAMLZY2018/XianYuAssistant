package com.feijimiao.xianyuassistant.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 闲鱼API调用工具类（带自动刷新机制）
 * 参考Python Demo的被动刷新策略
 */
@Slf4j
@Component
public class XianyuApiCallUtils {
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.CookieRefreshService cookieRefreshService;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.AccountService accountService;

    @Autowired
    @Lazy
    private com.feijimiao.xianyuassistant.service.AccountRiskGuardService riskGuardService;

    @Autowired
    private com.feijimiao.xianyuassistant.service.AccountMtopPacer accountMtopPacer;
    
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<Long, ReentrantLock> cookieUpdateLocks = new ConcurrentHashMap<>();
    
    /**
     * 最大重试次数
     */
    private static final int MAX_RETRY_COUNT = 2;
    
    /**
     * 重试间隔（毫秒）
     */
    private static final long RETRY_INTERVAL = 500;
    
    /**
     * 调用闲鱼API（带自动刷新机制）
     * 
     * @param accountId 账号ID
     * @param apiName API名称
     * @param dataMap 数据Map
     * @param cookiesStr Cookie字符串
     * @return API响应结果
     */
    public ApiCallResult callApiWithRetry(Long accountId, String apiName, 
                                          Map<String, Object> dataMap, String cookiesStr) {
        return callApiWithRetry(accountId, apiName, dataMap, cookiesStr, null, null, 0);
    }

    public ApiCallResult callApiWithRetry(Long accountId, String apiName,
                                          Map<String, Object> dataMap, String cookiesStr,
                                          Map<String, String> extraHeaders) {
        return callApiWithRetry(accountId, apiName, dataMap, cookiesStr, extraHeaders, null, 0);
    }

    public ApiCallResult callApiWithRetry(Long accountId, String apiName,
                                          Map<String, Object> dataMap, String cookiesStr,
                                          Map<String, String> extraHeaders,
                                          Map<String, String> extraQueryParams) {
        return callApiWithRetry(accountId, apiName, dataMap, cookiesStr, extraHeaders, extraQueryParams, 0);
    }
    
    private ApiCallResult callApiWithRetry(Long accountId, String apiName,
                                           Map<String, Object> dataMap, String cookiesStr,
                                           int retryCount) {
        return callApiWithRetry(accountId, apiName, dataMap, cookiesStr, null, null, retryCount);
    }

    private ApiCallResult callApiWithRetry(Long accountId, String apiName,
                                           Map<String, Object> dataMap, String cookiesStr,
                                           Map<String, String> extraHeaders,
                                           int retryCount) {
        return callApiWithRetry(accountId, apiName, dataMap, cookiesStr, extraHeaders, null, retryCount);
    }

    private ApiCallResult callApiWithRetry(Long accountId, String apiName,
                                           Map<String, Object> dataMap, String cookiesStr,
                                           Map<String, String> extraHeaders,
                                           Map<String, String> extraQueryParams,
                                           int retryCount) {
        try {
            if (riskGuardService != null && !riskGuardService.isOperationAllowed(accountId, "INTERACTIVE")) {
                return new ApiCallResult(false, null, "账号当前处于风控冷却或人工处理状态", false);
            }
            accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId),
                    com.feijimiao.xianyuassistant.service.AccountMtopPacer.PacingTier.INTERACTIVE);
            XianyuApiUtils.ApiCallResultWithHeaders result = XianyuApiUtils.callApiWithHeaders(apiName, dataMap, cookiesStr, null, null, extraHeaders, extraQueryParams);

            String response = result.getBody();
            if (response == null || response.isEmpty()) {
                log.error("【账号{}】API调用失败：响应为空", accountId);
                return new ApiCallResult(false, null, "响应为空", false);
            }

            // 2. 【关键】处理响应中的Set-Cookie（参考Python: session自动处理 + clear_duplicate_cookies）
            List<String> setCookieHeaders = result.getSetCookieHeaders();
            if (!setCookieHeaders.isEmpty()) {
                log.info("【账号{}】检测到响应中的Set-Cookie，数量: {}", accountId, setCookieHeaders.size());
                // 更新Cookie到数据库
                updateCookiesFromResponse(accountId, cookiesStr, setCookieHeaders);
            }

            // 3. 解析响应
            @SuppressWarnings("unchecked")
            Map<String, Object> responseMap = objectMapper.readValue(response, Map.class);

            @SuppressWarnings("unchecked")
            List<String> ret = (List<String>) responseMap.get("ret");

            if (ret == null || ret.isEmpty()) {
                log.error("【账号{}】API响应格式错误：缺少ret字段", accountId);
                return new ApiCallResult(false, response, "响应格式错误", false);
            }

            String retCode = ret.get(0);

            // 4. 检查是否成功
            if (retCode.contains("SUCCESS")) {
                if (riskGuardService != null) {
                    riskGuardService.recordSuccess(accountId, "INTERACTIVE");
                }
                log.info("【账号{}】API调用成功: {}", accountId, apiName);
                return new ApiCallResult(true, response, null, false);
            }

            // 5. 检查是否需要刷新Cookie（令牌过期）
            if (isTokenExpired(retCode)) {
                log.warn("【账号{}】检测到令牌过期，尝试自动刷新... (重试次数: {}/{})",
                        accountId, retryCount, MAX_RETRY_COUNT);

                // 检查是否超过最大重试次数
                if (retryCount >= MAX_RETRY_COUNT) {
                    log.error("【账号{}】令牌刷新重试次数已达上限，停止重试", accountId);
                    return new ApiCallResult(false, response, "令牌过期且自动刷新失败", true);
                }

                // 尝试刷新Cookie
                boolean refreshSuccess = cookieRefreshService.refreshCookie(accountId);

                if (refreshSuccess) {
                    log.info("【账号{}】Cookie刷新成功，准备重试API调用...", accountId);

                    // 等待一小段时间
                    Thread.sleep(RETRY_INTERVAL);

                    // 获取新的Cookie
                    String newCookieStr = accountService.getCookieByAccountId(accountId);
                    if (newCookieStr != null && !newCookieStr.isEmpty()) {
                        // 递归调用，重试API
                        return callApiWithRetry(accountId, apiName, dataMap, newCookieStr,
                                extraHeaders, extraQueryParams, retryCount + 1);
                    } else {
                        log.error("【账号{}】获取新Cookie失败", accountId);
                    }
                } else {
                    log.warn("【账号{}】Cookie自动刷新失败", accountId);
                }

                return new ApiCallResult(false, response, "令牌过期，自动刷新失败", true);
            }

            // 6. 检查是否触发风控
            if (isRiskControl(retCode)) {
                if (riskGuardService != null) {
                    riskGuardService.recordFailure(accountId, "INTERACTIVE", retCode, retCode, null);
                }
                log.error("【账号{}】触发风控: {}", accountId, retCode);
                return new ApiCallResult(false, response, "触发风控，需要人工处理", false);
            }

            // 7. 其他错误
            log.error("【账号{}】API调用失败: {}", accountId, retCode);
            return new ApiCallResult(false, response, retCode, false);

        } catch (Exception e) {
            log.error("【账号{}】API调用异常: apiName={}", accountId, apiName, e);
            return new ApiCallResult(false, null, "调用异常: " + e.getMessage(), false);
        }
    }

    /**
     * 从响应的Set-Cookie中更新Cookie
     * 参考Python: requests.Session自动处理Set-Cookie + clear_duplicate_cookies
     *
     * @param accountId 账号ID
     * @param currentCookieStr 当前Cookie字符串
     * @param setCookieHeaders 响应中的Set-Cookie列表
     */
    private void updateCookiesFromResponse(Long accountId, String currentCookieStr, List<String> setCookieHeaders) {
        ReentrantLock accountLock = cookieUpdateLocks.computeIfAbsent(accountId, ignored -> new ReentrantLock());
        accountLock.lock();
        try {
            String latestCookie = accountService.getCookieByAccountId(accountId);
            if (latestCookie == null || latestCookie.isEmpty()) {
                latestCookie = currentCookieStr;
            }
            String newCookieStr = mergeCookies(latestCookie, setCookieHeaders);

            newCookieStr = cookieRefreshService.clearDuplicateCookies(newCookieStr);

            if (!newCookieStr.equals(latestCookie)) {
                accountService.updateCookie(accountId, newCookieStr);
                log.info("【账号{}】Cookie已从响应Set-Cookie更新到数据库", accountId);
            }
        } catch (Exception e) {
            log.error("【账号{}】处理响应Set-Cookie失败", accountId, e);
        } finally {
            accountLock.unlock();
        }
    }

    /**
     * 合并Cookie（新Cookie覆盖旧Cookie）
     * 模拟Python requests.Session自动处理Set-Cookie的行为
     */
    private String mergeCookies(String oldCookieStr, List<String> newCookies) {
        Map<String, String> cookies = new java.util.LinkedHashMap<>();

        // 解析旧Cookie
        if (oldCookieStr != null && !oldCookieStr.isEmpty()) {
            String[] parts = oldCookieStr.split(";\\s*");
            for (String part : parts) {
                int idx = part.indexOf('=');
                if (idx > 0) {
                    String key = part.substring(0, idx);
                    String value = part.substring(idx + 1);
                    cookies.put(key, value);
                }
            }
        }

        // 解析新Cookie（Set-Cookie格式: name=value; Path=/; Domain=.goofish.com; ...）
        for (String newCookie : newCookies) {
            // 只提取第一个name=value对
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("^\\s*([^=;\\s]+)=([^;]*)");
            java.util.regex.Matcher matcher = pattern.matcher(newCookie);
            if (matcher.find()) {
                String key = matcher.group(1).trim();
                String value = matcher.group(2).trim();
                // 跳过删除Cookie（值为空）
                if (!value.isEmpty()) {
                    cookies.put(key, value);
                } else {
                    cookies.remove(key);
                }
            }
        }

        // 重新构建Cookie字符串
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(entry.getKey()).append("=").append(entry.getValue());
        }

        return sb.toString();
    }
    
    /**
     * 判断是否为令牌过期错误
     */
    private boolean isTokenExpired(String retCode) {
        return retCode.contains("FAIL_SYS_TOKEN_EXOIRED") ||  // 注意：API返回的拼写错误
               retCode.contains("FAIL_SYS_TOKEN_EXPIRED") ||
               retCode.contains("FAIL_SYS_SESSION_EXPIRED") ||
               retCode.contains("令牌过期");
    }
    
    /**
     * 判断是否为风控错误
     */
    private boolean isRiskControl(String retCode) {
        return retCode.contains("RGV587_ERROR") ||
               retCode.contains("被挤爆啦") ||
               retCode.contains("FAIL_SYS_USER_VALIDATE");
    }
    
    /**
     * API调用结果封装类
     */
    public static class ApiCallResult {
        private final boolean success;
        private final String response;
        private final String errorMessage;
        private final boolean tokenExpired;
        
        public ApiCallResult(boolean success, String response, String errorMessage, boolean tokenExpired) {
            this.success = success;
            this.response = response;
            this.errorMessage = errorMessage;
            this.tokenExpired = tokenExpired;
        }
        
        public boolean isSuccess() {
            return success;
        }
        
        public String getResponse() {
            return response;
        }
        
        public String getErrorMessage() {
            return errorMessage;
        }
        
        public boolean isTokenExpired() {
            return tokenExpired;
        }
        
        /**
         * 从响应中提取data字段
         */
        @SuppressWarnings("unchecked")
        public Map<String, Object> extractData() {
            if (response == null || response.isEmpty()) {
                return null;
            }
            
            try {
                ObjectMapper mapper = new ObjectMapper();
                Map<String, Object> responseMap = mapper.readValue(response, Map.class);
                return (Map<String, Object>) responseMap.get("data");
            } catch (Exception e) {
                log.error("提取data字段失败", e);
                return null;
            }
        }
    }
}
