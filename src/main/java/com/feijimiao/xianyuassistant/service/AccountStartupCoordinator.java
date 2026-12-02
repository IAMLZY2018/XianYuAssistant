package com.feijimiao.xianyuassistant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.feijimiao.xianyuassistant.controller.dto.StartupStatusDTO;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Service
public class AccountStartupCoordinator {

    @Autowired
    private XianyuAccountMapper accountMapper;

    @Autowired
    private WebSocketService webSocketService;

    @Autowired
    private AccountRiskGuardService riskGuardService;

    private final Object statusLock = new Object();
    private final AtomicLong generation = new AtomicLong();
    private StartupStatusDTO currentStatus = idleStatus();

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try {
            triggerStartAllEnabledAccounts();
        } catch (Exception e) {
            log.error("应用启动后调度账号 WebSocket 自动连接失败", e);
        }
    }

    public StartupStatusDTO getStartupStatus() {
        synchronized (statusLock) {
            StartupStatusDTO snapshot = copy(currentStatus);
            snapshot.setConnectedCount(connectedCount());
            return snapshot;
        }
    }

    public StartupStatusDTO triggerStartAllEnabledAccounts() {
        synchronized (statusLock) {
            if ("starting".equals(currentStatus.getStatus())) {
                currentStatus.setConnectedCount(connectedCount());
                return copy(currentStatus);
            }

            List<XianyuAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<XianyuAccount>()
                    .eq(XianyuAccount::getStatus, 1)
                    .and(q -> q.isNull(XianyuAccount::getAutoConnect)
                            .or().eq(XianyuAccount::getAutoConnect, 1))
                    .orderByAsc(XianyuAccount::getId));
            List<Long> eligibleAccountIds = new ArrayList<>();
            for (XianyuAccount account : accounts) {
                try {
                    if (riskGuardService.isOperationAllowed(account.getId(), "WS_CONNECT")) {
                        eligibleAccountIds.add(account.getId());
                    } else {
                        log.info("账号处于风控拦截状态，跳过自动启动: accountId={}", account.getId());
                    }
                } catch (Exception e) {
                    log.warn("读取账号风控状态失败，跳过自动启动: accountId={}", account.getId(), e);
                }
            }

            long runGeneration = generation.incrementAndGet();
            currentStatus = new StartupStatusDTO();
            currentStatus.setStatus(eligibleAccountIds.isEmpty() ? "completed" : "starting");
            currentStatus.setTotal(eligibleAccountIds.size());
            currentStatus.setProcessed(0);
            currentStatus.setConnectedCount(connectedCount());
            currentStatus.setMessage(eligibleAccountIds.isEmpty()
                    ? "没有符合自动连接条件的账号"
                    : "正在按间隔启动账号");

            if (!eligibleAccountIds.isEmpty()) {
                try {
                    webSocketService.startAccountsStaggeredAsync(eligibleAccountIds,
                            accountId -> markProcessed(runGeneration),
                            () -> markCompleted(runGeneration));
                } catch (RuntimeException e) {
                    if (generation.get() == runGeneration) {
                        currentStatus.setStatus("completed");
                        currentStatus.setMessage("启动任务调度失败，请检查服务日志");
                    }
                    log.error("调度账号错峰启动失败", e);
                }
            }
            return copy(currentStatus);
        }
    }

    public int stopAllAccounts() {
        synchronized (statusLock) {
            int connectedBeforeStop = connectedCount();
            generation.incrementAndGet();
            if ("starting".equals(currentStatus.getStatus())) {
                currentStatus.setStatus("cancelled");
                currentStatus.setMessage("已取消后台启动并停止全部账号");
            }
            webSocketService.stopAllWebSockets();
            currentStatus.setConnectedCount(connectedCount());
            return connectedBeforeStop;
        }
    }

    private void markProcessed(long runGeneration) {
        synchronized (statusLock) {
            if (generation.get() != runGeneration || !"starting".equals(currentStatus.getStatus())) {
                return;
            }
            currentStatus.setProcessed(Math.min(currentStatus.getTotal(), currentStatus.getProcessed() + 1));
            currentStatus.setConnectedCount(connectedCount());
            currentStatus.setMessage("已处理 " + currentStatus.getProcessed() + "/" + currentStatus.getTotal() + " 个账号");
        }
    }

    private void markCompleted(long runGeneration) {
        synchronized (statusLock) {
            if (generation.get() != runGeneration || !"starting".equals(currentStatus.getStatus())) {
                return;
            }
            currentStatus.setStatus("completed");
            currentStatus.setProcessed(currentStatus.getTotal());
            currentStatus.setConnectedCount(connectedCount());
            currentStatus.setMessage("账号错峰启动处理完成");
        }
    }

    private int connectedCount() {
        Map<Long, Boolean> states = webSocketService.getAllConnectionStates();
        return (int) states.values().stream().filter(Boolean.TRUE::equals).count();
    }

    private static StartupStatusDTO idleStatus() {
        StartupStatusDTO status = new StartupStatusDTO();
        status.setStatus("idle");
        status.setTotal(0);
        status.setProcessed(0);
        status.setConnectedCount(0);
        status.setMessage("尚未启动后台账号连接");
        return status;
    }

    private static StartupStatusDTO copy(StartupStatusDTO status) {
        StartupStatusDTO copy = new StartupStatusDTO();
        copy.setStatus(status.getStatus());
        copy.setTotal(status.getTotal());
        copy.setProcessed(status.getProcessed());
        copy.setConnectedCount(status.getConnectedCount());
        copy.setMessage(status.getMessage());
        return copy;
    }
}
