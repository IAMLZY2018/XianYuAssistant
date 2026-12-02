package com.feijimiao.xianyuassistant.service;

import java.util.Map;

public interface AccountRiskGuardService {
    boolean isOperationAllowed(Long accountId, String operation);
    boolean isSessionRenewalCooled(Long accountId);
    void recordSuccess(Long accountId, String operation);
    void recordFailure(Long accountId, String operation, String riskCode, String reason, String captchaUrl);
    void recordSessionExpired(Long accountId, String operation, String reason);
    Map<String, Object> getRiskStatus(Long accountId);
    Map<String, Object> getRiskLogs(Long accountId, int limit);
    boolean clearRiskStateManually(Long accountId, String note);
    void evictAccountCache(Long accountId);
}
