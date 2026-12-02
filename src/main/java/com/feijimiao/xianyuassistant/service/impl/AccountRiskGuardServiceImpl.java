package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuAccountRiskState;
import com.feijimiao.xianyuassistant.entity.XianyuRiskControlLog;
import com.feijimiao.xianyuassistant.enums.RiskLevel;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountRiskStateMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuRiskControlLogMapper;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.WebSocketService;
import com.feijimiao.xianyuassistant.utils.SensitiveMaskUtils;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Service
public class AccountRiskGuardServiceImpl implements AccountRiskGuardService {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final long NOTICE_DEBOUNCE_MINUTES = 30;
    private final ConcurrentHashMap<Long, XianyuAccountRiskState> stateCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ReentrantLock> accountLocks = new ConcurrentHashMap<>();

    @Autowired
    private XianyuAccountRiskStateMapper stateMapper;
    @Autowired
    private XianyuRiskControlLogMapper logMapper;
    @Autowired
    private XianyuAccountMapper accountMapper;
    @Autowired(required = false)
    private EmailNotifyService emailNotifyService;
    @Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private WebSocketService webSocketService;

    @PostConstruct
    public void loadPersistedStates() {
        stateMapper.selectAllStates().forEach(state -> stateCache.put(state.getXianyuAccountId(), state));
    }

    @Override
    public boolean isOperationAllowed(Long accountId, String operation) {
        if (accountId == null || accountId <= 0) {
            return false;
        }
        return withAccountLock(accountId, state -> {
            RiskLevel level = parseLevel(state.getRiskLevel());
            if (level == RiskLevel.RISK_BLOCKED) {
                return false;
            }
            if (level == RiskLevel.COOLDOWN && isFuture(state.getCooldownUntil())) {
                return false;
            }
            return !isSessionRenewalOperation(operation) || !isFuture(state.getSessionCooldownUntil());
        });
    }

    @Override
    public boolean isSessionRenewalCooled(Long accountId) {
        return accountId != null && withAccountLock(accountId, state -> isFuture(state.getSessionCooldownUntil()));
    }

    @Override
    public void recordSuccess(Long accountId, String operation) {
        withAccountLock(accountId, state -> {
            LocalDate today = LocalDate.now();
            resetDailyCounterIfNeeded(state, today);
            state.setDailyRequestCount(value(state.getDailyRequestCount()) + 1);
            state.setConsecutiveFailCount(0);
            if (parseLevel(state.getRiskLevel()) == RiskLevel.COOLDOWN && !isFuture(state.getCooldownUntil())) {
                state.setRiskLevel(RiskLevel.NORMAL.name());
                state.setRiskCode(null);
                state.setRiskReason(null);
                state.setCooldownUntil(null);
                appendLog(accountId, "cooldown_recovered", operation, null, "限流冷却结束后请求成功");
            }
            saveState(state);
            return null;
        });
    }

    @Override
    public void recordFailure(Long accountId, String operation, String riskCode, String reason, String captchaUrl) {
        if (accountId == null || accountId <= 0) {
            return;
        }
        boolean blocked = withAccountLock(accountId, state -> {
            resetDailyCounterIfNeeded(state, LocalDate.now());
            state.setDailyRequestCount(value(state.getDailyRequestCount()) + 1);
            state.setConsecutiveFailCount(value(state.getConsecutiveFailCount()) + 1);
            String safeReason = safeReason(reason);
            state.setRiskCode(safeText(riskCode, 100));
            state.setRiskReason(safeReason);
            state.setCaptchaUrl(safeText(captchaUrl, 1000));
            RiskLevel previousLevel = parseLevel(state.getRiskLevel());
            if (previousLevel == RiskLevel.RISK_BLOCKED) {
                state.setRiskLevel(RiskLevel.RISK_BLOCKED.name());
                appendLog(accountId, "operation_blocked", operation, riskCode, safeReason);
            } else if (isRiskBlock(riskCode, reason)) {
                state.setRiskLevel(RiskLevel.RISK_BLOCKED.name());
                state.setCooldownUntil(null);
                appendLog(accountId, "risk_blocked", operation, riskCode, safeReason);
                notifyRiskIfDue(accountId, state, safeReason);
            } else if (isRateLimit(riskCode, reason)) {
                state.setRiskLevel(RiskLevel.COOLDOWN.name());
                state.setCooldownUntil(TIME_FORMAT.format(nextCooldown(value(state.getConsecutiveFailCount()))));
                appendLog(accountId, "rate_limited", operation, riskCode, safeReason);
            } else {
                appendLog(accountId, "operation_failed", operation, riskCode, safeReason);
                if (previousLevel == RiskLevel.RISK_BLOCKED) {
                    state.setRiskLevel(RiskLevel.RISK_BLOCKED.name());
                }
            }
            saveState(state);
            return parseLevel(state.getRiskLevel()) == RiskLevel.RISK_BLOCKED;
        });
        if (blocked && webSocketService != null) {
            try {
                webSocketService.forceStopForRiskControl(accountId, "账号风控状态进入 RISK_BLOCKED");
            } catch (Exception e) {
                log.warn("【账号{}】风控熔断停止 WebSocket 失败", accountId, e);
            }
        }
    }

    @Override
    public void recordSessionExpired(Long accountId, String operation, String reason) {
        if (accountId == null || accountId <= 0) {
            return;
        }
        withAccountLock(accountId, state -> {
            state.setSessionCooldownUntil(TIME_FORMAT.format(LocalDateTime.now().plusMinutes(10)));
            state.setRiskCode("SESSION_EXPIRED");
            state.setRiskReason(safeReason(reason));
            appendLog(accountId, "session_expired", operation, "SESSION_EXPIRED", safeReason(reason));
            saveState(state);
            return null;
        });
        if (webSocketService != null) {
            try {
                webSocketService.forceStopForRiskControl(accountId, "账号会话过期，暂停 WebSocket 连接");
            } catch (Exception e) {
                log.warn("【账号{}】会话过期后停止 WebSocket 失败", accountId, e);
            }
        }
    }

    @Override
    public Map<String, Object> getRiskStatus(Long accountId) {
        return withAccountLock(accountId, state -> {
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("accountId", accountId);
            status.put("riskLevel", state.getRiskLevel());
            status.put("riskCode", state.getRiskCode());
            status.put("riskReason", state.getRiskReason());
            status.put("captchaUrl", state.getCaptchaUrl());
            status.put("cooldownUntil", state.getCooldownUntil());
            status.put("sessionCooldownUntil", state.getSessionCooldownUntil());
            status.put("consecutiveFailCount", value(state.getConsecutiveFailCount()));
            status.put("dailyRequestCount", value(state.getDailyRequestCount()));
            status.put("dailyRequestDate", state.getDailyRequestDate());
            status.put("updatedTime", state.getUpdatedTime());
            return status;
        });
    }

    @Override
    public Map<String, Object> getRiskLogs(Long accountId, int limit) {
        int safeLimit = Math.max(1, Math.min(200, limit));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", logMapper.selectRecent(accountId, safeLimit));
        Map<String, Object> todayStats = new LinkedHashMap<>();
        for (Map<String, Object> row : logMapper.selectTodayStats()) {
            todayStats.put(String.valueOf(row.get("eventType")), row.get("count"));
        }
        result.put("todayStats", todayStats);
        return result;
    }

    @Override
    public boolean clearRiskStateManually(Long accountId, String note) {
        if (accountId == null || accountId <= 0) {
            return false;
        }
        return withAccountLock(accountId, state -> {
            state.setRiskLevel(RiskLevel.NORMAL.name());
            state.setRiskCode(null);
            state.setRiskReason(null);
            state.setCaptchaUrl(null);
            state.setCooldownUntil(null);
            state.setSessionCooldownUntil(null);
            state.setConsecutiveFailCount(0);
            saveState(state);
            appendLog(accountId, "manual_clear", "ADMIN", null, safeText(note, 500));
            return true;
        });
    }

    @Override
    public void evictAccountCache(Long accountId) {
        if (accountId == null || accountId <= 0) {
            return;
        }
        ReentrantLock lock = accountLocks.computeIfAbsent(accountId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            stateCache.remove(accountId);
            accountLocks.remove(accountId, lock);
        } finally {
            lock.unlock();
        }
    }

    private XianyuAccountRiskState currentState(Long accountId) {
        if (accountId == null) {
            return newState(null);
        }
        return stateCache.computeIfAbsent(accountId, id -> {
            XianyuAccountRiskState persisted = stateMapper.selectById(id);
            return persisted == null ? newState(id) : persisted;
        });
    }

    private void saveState(XianyuAccountRiskState state) {
        state.setUpdatedTime(TIME_FORMAT.format(LocalDateTime.now()));
        stateMapper.upsert(state);
        stateCache.put(state.getXianyuAccountId(), state);
    }

    private void appendLog(Long accountId, String eventType, String operation, String riskCode, String reason) {
        XianyuRiskControlLog event = new XianyuRiskControlLog();
        event.setXianyuAccountId(accountId);
        event.setEventType(eventType);
        event.setOperation(safeText(operation, 100));
        event.setRiskCode(safeText(riskCode, 100));
        event.setReason(safeText(reason, 500));
        logMapper.insertLog(event);
    }

    private void notifyRiskIfDue(Long accountId, XianyuAccountRiskState state, String reason) {
        if (emailNotifyService == null) {
            return;
        }
        LocalDateTime lastNotice = parseTime(state.getLastNoticeTime());
        if (lastNotice != null && lastNotice.plusMinutes(NOTICE_DEBOUNCE_MINUTES).isAfter(LocalDateTime.now())) {
            return;
        }
        XianyuAccount account = accountMapper.selectById(accountId);
        try {
            emailNotifyService.sendCaptchaRequiredEmail(accountId, account == null ? null : account.getAccountNote(), reason);
            state.setLastNoticeTime(TIME_FORMAT.format(LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("【账号{}】发送风控告警邮件失败", accountId, e);
        }
    }

    private LocalDateTime nextCooldown(int failures) {
        int index = Math.min(2, Math.max(0, failures - 1));
        long baseMinutes = new long[]{5, 15, 30}[index];
        double jitter = ThreadLocalRandom.current().nextDouble(0.8, 1.2);
        return LocalDateTime.now().plusSeconds(Math.max(1, Math.round(baseMinutes * 60 * jitter)));
    }

    private void resetDailyCounterIfNeeded(XianyuAccountRiskState state, LocalDate today) {
        String todayText = today.toString();
        if (!todayText.equals(state.getDailyRequestDate())) {
            state.setDailyRequestDate(todayText);
            state.setDailyRequestCount(0);
        }
    }

    private boolean isFuture(String dateText) {
        LocalDateTime date = parseTime(dateText);
        return date != null && date.isAfter(LocalDateTime.now());
    }

    private LocalDateTime parseTime(String dateText) {
        if (dateText == null || dateText.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(dateText, TIME_FORMAT);
        } catch (Exception ignored) {
            try {
                return LocalDateTime.parse(dateText.replace(' ', 'T'));
            } catch (Exception ignoredAgain) {
                return null;
            }
        }
    }

    private boolean isRiskBlock(String riskCode, String reason) {
        String text = String.valueOf(riskCode) + " " + String.valueOf(reason);
        return text.contains("RGV587") || text.contains("CAPTCHA") || text.contains("验证码") || text.contains("滑块");
    }

    private boolean isRateLimit(String riskCode, String reason) {
        String text = String.valueOf(riskCode) + " " + String.valueOf(reason);
        return text.contains("RATE_LIMIT") || text.contains("被挤爆") || text.contains("429");
    }

    private boolean isSessionRenewalOperation(String operation) {
        return operation != null && (operation.contains("SESSION") || operation.contains("TOKEN_RENEW"));
    }

    private RiskLevel parseLevel(String value) {
        try {
            return value == null ? RiskLevel.NORMAL : RiskLevel.valueOf(value);
        } catch (IllegalArgumentException e) {
            return RiskLevel.NORMAL;
        }
    }

    private int value(Integer number) {
        return number == null ? 0 : number;
    }

    private String safeReason(String value) {
        return safeText(SensitiveMaskUtils.maskText(value), 500);
    }

    private String safeText(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String clean = SensitiveMaskUtils.maskText(value);
        return clean.length() <= maxLength ? clean : clean.substring(0, maxLength);
    }

    private XianyuAccountRiskState newState(Long accountId) {
        XianyuAccountRiskState state = new XianyuAccountRiskState();
        state.setXianyuAccountId(accountId);
        state.setRiskLevel(RiskLevel.NORMAL.name());
        state.setConsecutiveFailCount(0);
        state.setDailyRequestCount(0);
        state.setDailyRequestDate(LocalDate.now().toString());
        return state;
    }

    private <T> T withAccountLock(Long accountId, java.util.function.Function<XianyuAccountRiskState, T> action) {
        ReentrantLock accountLock = accountLocks.computeIfAbsent(accountId, ignored -> new ReentrantLock());
        accountLock.lock();
        try {
            return action.apply(currentState(accountId));
        } finally {
            accountLock.unlock();
        }
    }
}
