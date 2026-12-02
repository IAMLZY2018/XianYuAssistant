package com.feijimiao.xianyuassistant.service;

public interface OrderReconciliationService {
    void recordPendingReconciliation(Long accountId, String orderId, String kind, String reason);

    void recordUncertainWsSend(Long accountId, String orderId, String reason);

    boolean hasUncertainWsSend(Long accountId, String orderId);

    void runReconciliationScan();
}
