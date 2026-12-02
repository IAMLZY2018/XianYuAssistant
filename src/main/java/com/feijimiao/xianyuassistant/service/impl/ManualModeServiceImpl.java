package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.config.WebSocketConfig;
import com.feijimiao.xianyuassistant.service.ManualModeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 人工接管模式服务实现
 * 参考Python代码的人工接管管理逻辑
 */
@Slf4j
@Service
public class ManualModeServiceImpl implements ManualModeService {

    private static final long LEGACY_ACCOUNT_ID = 0L;

    @Autowired
    private WebSocketConfig config;
    
    // 人工接管模式的会话集合
    private final Map<String, Long> manualModeConversations = new ConcurrentHashMap<>();
    
    @Override
    public boolean isManualMode(String chatId) {
        return isManualMode(LEGACY_ACCOUNT_ID, chatId);
    }

    @Override
    public boolean isManualMode(Long accountId, String chatId) {
        String key = key(accountId, chatId);
        if (key == null) {
            return false;
        }
        Long timestamp = manualModeConversations.get(key);
        if (timestamp == null) {
            return false;
        }
        
        long currentTime = System.currentTimeMillis() / 1000;
        long timeout = config.getManualModeTimeout();
        
        if (currentTime - timestamp > timeout) {
            manualModeConversations.remove(key, timestamp);
            log.info("人工接管模式超时退出: accountId={}, chatId={}", accountId, chatId);
            return false;
        }
        
        return true;
    }
    
    @Override
    public String toggleManualMode(String chatId) {
        return toggleManualMode(LEGACY_ACCOUNT_ID, chatId);
    }

    @Override
    public String toggleManualMode(Long accountId, String chatId) {
        if (isManualMode(accountId, chatId)) {
            exitManualMode(accountId, chatId);
            return "auto";
        } else {
            enterManualMode(accountId, chatId);
            return "manual";
        }
    }
    
    @Override
    public void enterManualMode(String chatId) {
        enterManualMode(LEGACY_ACCOUNT_ID, chatId);
    }

    @Override
    public void enterManualMode(Long accountId, String chatId) {
        String key = key(accountId, chatId);
        if (key == null) {
            return;
        }
        long currentTime = System.currentTimeMillis() / 1000;
        manualModeConversations.put(key, currentTime);
        log.info("✅ 进入人工接管模式: accountId={}, chatId={}", accountId, chatId);
    }
    
    @Override
    public void exitManualMode(String chatId) {
        exitManualMode(LEGACY_ACCOUNT_ID, chatId);
    }

    @Override
    public void exitManualMode(Long accountId, String chatId) {
        String key = key(accountId, chatId);
        if (key != null) {
            manualModeConversations.remove(key);
            log.info("✅ 退出人工接管模式: accountId={}, chatId={}", accountId, chatId);
        }
    }
    
    @Override
    public Map<String, Long> getAllManualModeConversations() {
        return new ConcurrentHashMap<>(manualModeConversations);
    }
    
    @Override
    public int cleanupExpiredManualModes() {
        int count = 0;
        long currentTime = System.currentTimeMillis() / 1000;
        long timeout = config.getManualModeTimeout();
        
        for (Map.Entry<String, Long> entry : manualModeConversations.entrySet()) {
            if (currentTime - entry.getValue() > timeout) {
                if (manualModeConversations.remove(entry.getKey(), entry.getValue())) {
                    count++;
                }
            }
        }
        
        if (count > 0) {
            log.info("清理超时人工接管模式会话: {}个", count);
        }
        
        return count;
    }
    
    /**
     * 定时清理超时的人工接管模式会话
     * 每5分钟执行一次
     */
    @Scheduled(fixedRate = 300000)
    public void scheduledCleanup() {
        cleanupExpiredManualModes();
    }

    private String key(Long accountId, String chatId) {
        if (accountId == null || accountId < 0 || chatId == null || chatId.isBlank()) {
            return null;
        }
        return accountId + ":" + chatId;
    }
}
