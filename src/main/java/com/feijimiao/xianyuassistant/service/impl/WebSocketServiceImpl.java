package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.config.WebSocketConfig;
import com.feijimiao.xianyuassistant.constants.OperationConstants;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.OperationLogService;

import com.feijimiao.xianyuassistant.service.WebSocketService;
import com.feijimiao.xianyuassistant.service.WebSocketTokenService;
import com.feijimiao.xianyuassistant.utils.XianyuSignUtils;
import com.feijimiao.xianyuassistant.websocket.WebSocketInitializer;
import com.feijimiao.xianyuassistant.websocket.WebSocketMessageHandler;
import com.feijimiao.xianyuassistant.websocket.XianyuWebSocketClient;
import com.feijimiao.xianyuassistant.enums.WsSendStatus;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * WebSocket服务实现类
 * 参考Python代码的XianyuAutoAsync类
 * 增强功能：
 * 1. Token自动刷新机制
 * 2. 心跳超时检测
 * 3. 连接重连机制
 */
@Slf4j
@Service
public class WebSocketServiceImpl implements WebSocketService {

    @Autowired
    @Lazy
    private AccountService accountService;
    
    @Autowired
    private WebSocketMessageHandler messageHandler;
    
    @Autowired
    @Lazy
    private WebSocketTokenService tokenService;
    
    @Autowired
    private WebSocketInitializer initializer;
    
    @Autowired
    private WebSocketConfig config;
    
    @Autowired
    private com.feijimiao.xianyuassistant.utils.AccountDisplayNameUtils displayNameUtils;
    
    @Autowired
    private OperationLogService operationLogService;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.CookieRefreshService cookieRefreshService;

    @Autowired(required = false)
    private com.feijimiao.xianyuassistant.service.EmailNotifyService emailNotifyService;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper xianyuAccountMapper;


    // 存储WebSocket客户端
    private final Map<Long, XianyuWebSocketClient> webSocketClients = new ConcurrentHashMap<>();
    
    // 心跳定时器
    private final ScheduledExecutorService heartbeatScheduler = Executors.newScheduledThreadPool(4);
    
    // 心跳任务
    private final Map<Long, ScheduledFuture<?>> heartbeatTasks = new ConcurrentHashMap<>();
    
    // Token刷新定时器
    private final ScheduledExecutorService tokenRefreshScheduler = Executors.newScheduledThreadPool(2);
    
    // Token刷新任务
    private final Map<Long, ScheduledFuture<?>> tokenRefreshTasks = new ConcurrentHashMap<>();
    
    // 心跳响应时间记录
    private final Map<Long, Long> lastHeartbeatResponseTimes = new ConcurrentHashMap<>();
    
    // 心跳发送时间记录（参考Python的last_heartbeat_time）
    private final Map<Long, Long> lastHeartbeatSendTimes = new ConcurrentHashMap<>();
    
    // Token刷新时间记录
    private final Map<Long, Long> lastTokenRefreshTimes = new ConcurrentHashMap<>();
    
    // 连接重启标志
    private final Map<Long, Boolean> connectionRestartFlags = new ConcurrentHashMap<>();
    
    // 重连任务（防止重复重连）
    private final Map<Long, Future<?>> reconnectTasks = new ConcurrentHashMap<>();
    
    // 重连执行器（参考Python的异步重连）
    private final ScheduledExecutorService reconnectExecutor = Executors.newScheduledThreadPool(
            Math.max(4, Runtime.getRuntime().availableProcessors()));

    private final ExecutorService startupExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "account-startup");
        thread.setDaemon(true);
        return thread;
    });
    private final Object startupTaskLock = new Object();
    private final Object stopAllLock = new Object();
    private volatile Future<?> startupTask;
    private volatile boolean stoppingAll;
    private final java.util.concurrent.atomic.AtomicLong stopAllGeneration = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.Set<Long> startsInFlight = ConcurrentHashMap.newKeySet();

    private final ExecutorService wsMessageExecutor = new ThreadPoolExecutor(8, 16, 60, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(500), new ThreadPoolExecutor.CallerRunsPolicy());

    private final ConcurrentHashMap<Long, ReentrantLock> accountLifecycleLocks = new ConcurrentHashMap<>();
    private final java.util.Set<Long> stoppingAccounts = ConcurrentHashMap.newKeySet();

    @Autowired
    @Lazy
    private com.feijimiao.xianyuassistant.service.AccountRiskGuardService riskGuardService;
    
    // 重连次数记录（参考Python的无限重连但有退避）
    private final Map<Long, AtomicInteger> reconnectAttemptCounts = new ConcurrentHashMap<>();

    // 邮件通知防抖记录（避免频繁发送）
    private final Map<Long, Long> lastDisconnectNotifyTimes = new ConcurrentHashMap<>();

    // 重连失败达到此次数后触发邮件通知
    private static final int RECONNECT_NOTIFY_THRESHOLD = 3;

    // 邮件通知最小间隔（10分钟）
    private static final long NOTIFY_INTERVAL_MS = 10 * 60 * 1000;

    @Override
    public boolean beginStopping(Long accountId) {
        return accountId != null && accountId > 0 && stoppingAccounts.add(accountId);
    }

    @Override
    public void endStopping(Long accountId) {
        if (accountId != null) {
            stoppingAccounts.remove(accountId);
        }
    }

    /**
     * 闲鱼WebSocket URL
     * 参考Python代码：wss://wss-goofish.dingtalk.com/
     */
    private static final String WEBSOCKET_URL = "wss://wss-goofish.dingtalk.com/";

    @Override
    public boolean startWebSocket(Long accountId) {
        return startWebSocketForGeneration(accountId, stopAllGeneration.get());
    }

    private boolean startWebSocketForGeneration(Long accountId, long expectedGeneration) {
        return withAccountLifecycleLock(accountId, () -> {
            if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
                log.info("账号启动被全局停机或删除栅栏拦截: accountId={}", accountId);
                return false;
            }
            startsInFlight.add(accountId);
            try {
                return startWebSocketInternal(accountId);
            } finally {
                startsInFlight.remove(accountId);
            }
        });
    }

    boolean startWebSocketInternal(Long accountId) {
        try {
            if (stoppingAll || stoppingAccounts.contains(accountId)) {
                log.info("账号正在删除，拒绝启动WebSocket: accountId={}", accountId);
                return false;
            }
            log.info("启动WebSocket连接: accountId={}", accountId);

            if (!riskGuardService.isOperationAllowed(accountId, "WS_CONNECT")) {
                forceStopForRiskControl(accountId, "账号处于风控拦截状态");
                return false;
            }

            // 检查是否已经连接
            if (webSocketClients.containsKey(accountId)) {
                XianyuWebSocketClient existingClient = webSocketClients.get(accountId);
                if (existingClient.isConnected()) {
                    log.info("WebSocket已连接: accountId={}", accountId);
                    return true;
                } else {
                    // 关闭旧连接
                    stopWebSocket(accountId);
                }
            }

            // 获取Cookie
            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                log.error("未找到账号Cookie: accountId={}", accountId);
                throw new com.feijimiao.xianyuassistant.exception.CookieNotFoundException("未找到账号Cookie，请先配置Cookie");
            }

            // 解析Cookie
            Map<String, String> cookies = XianyuSignUtils.parseCookies(cookieStr);
            
            // 生成设备ID（参考Python的generate_device_id）
            String unb = cookies.get("unb");
            if (unb == null || unb.isEmpty()) {
                log.error("Cookie中缺少unb字段: accountId={}", accountId);
                throw new com.feijimiao.xianyuassistant.exception.CookieExpiredException("Cookie中缺少unb字段，Cookie可能已过期或无效");
            }
            // 使用持久化的设备ID（如果数据库中已有则使用，否则生成新的并保存）
            String deviceId = accountService.getOrGenerateDeviceId(accountId, unb);
            if (deviceId == null || deviceId.isEmpty()) {
                log.error("获取或生成设备ID失败: accountId={}", accountId);
                throw new RuntimeException("无法获取或生成设备ID");
            }
            log.info("使用设备ID: accountId={}, deviceId={}", accountId, deviceId);
            
            // 获取accessToken（参考Python的refresh_token）
            log.info("正在获取accessToken: accountId={}", accountId);
            String accessToken = tokenService.getAccessToken(accountId);
            if (accessToken == null || accessToken.isEmpty()) {
                log.error("获取accessToken失败: accountId={}", accountId);
                log.error("无法继续WebSocket连接，请检查Cookie是否有效");
                throw new com.feijimiao.xianyuassistant.exception.TokenInvalidException("无法获取WebSocket Token，请检查Cookie是否有效");
            }
            log.info("accessToken获取成功: accountId={}, token长度={}", accountId, accessToken.length());
            
            // 调用通用连接方法
            return connectWebSocket(accountId, cookieStr, deviceId, accessToken, unb);

        } catch (com.feijimiao.xianyuassistant.exception.CaptchaRequiredException e) {
            log.warn("启动WebSocket需要滑块验证: accountId={}, url={}", accountId, e.getCaptchaUrl());
            throw e; // 重新抛出，让Controller处理
        } catch (Exception e) {
            log.error("启动WebSocket失败: accountId={}", accountId, e);
            return false;
        }
    }

    @Override
    public boolean startWebSocketWithToken(Long accountId, String accessToken) {
        long expectedGeneration = stopAllGeneration.get();
        return withAccountLifecycleLock(accountId, () -> {
            if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
                return false;
            }
            startsInFlight.add(accountId);
            try {
                return startWebSocketWithTokenInternal(accountId, accessToken);
            } finally {
                startsInFlight.remove(accountId);
            }
        });
    }

    private boolean startWebSocketWithTokenInternal(Long accountId, String accessToken) {
        try {
            if (stoppingAll || stoppingAccounts.contains(accountId)) {
                log.info("账号正在删除，拒绝使用Token启动WebSocket: accountId={}", accountId);
                return false;
            }
            log.info("========== 使用手动Token启动WebSocket连接 ==========");
            if (!riskGuardService.isOperationAllowed(accountId, "WS_CONNECT")) {
                forceStopForRiskControl(accountId, "账号处于风控拦截状态");
                return false;
            }
            log.info("【账号{}】accountId={}", accountId, accountId);
            log.info("【账号{}】accessToken长度={}", accountId, accessToken != null ? accessToken.length() : 0);
            log.info("【账号{}】手动Token已提供，长度={}", accountId,
                    accessToken != null ? accessToken.length() : 0);

            // 检查是否已经连接
            if (webSocketClients.containsKey(accountId)) {
                XianyuWebSocketClient existingClient = webSocketClients.get(accountId);
                if (existingClient.isConnected()) {
                    log.info("【账号{}】WebSocket已连接", accountId);
                    return true;
                } else {
                    // 关闭旧连接
                    log.info("【账号{}】关闭旧连接", accountId);
                    stopWebSocket(accountId);
                }
            }

            // 获取Cookie
            String cookieStr = accountService.getCookieByAccountId(accountId);
            if (cookieStr == null || cookieStr.isEmpty()) {
                log.error("【账号{}】未找到账号Cookie", accountId);
                throw new com.feijimiao.xianyuassistant.exception.CookieNotFoundException("未找到账号Cookie，请先配置Cookie");
            }
            log.info("【账号{}】Cookie长度={}", accountId, cookieStr.length());

            // 解析Cookie
            Map<String, String> cookies = XianyuSignUtils.parseCookies(cookieStr);
            log.info("【账号{}】解析到{}个Cookie字段", accountId, cookies.size());
            
            // 生成设备ID
            String unb = cookies.get("unb");
            if (unb == null || unb.isEmpty()) {
                log.error("【账号{}】Cookie中缺少unb字段", accountId);
                throw new com.feijimiao.xianyuassistant.exception.CookieExpiredException("Cookie中缺少unb字段，Cookie可能已过期或无效");
            }
            // 使用持久化的设备ID
            String deviceId = accountService.getOrGenerateDeviceId(accountId, unb);
            if (deviceId == null || deviceId.isEmpty()) {
                log.error("【账号{}】获取或生成设备ID失败", accountId);
                throw new RuntimeException("无法获取或生成设备ID");
            }
            log.info("【账号{}】设备ID={}", accountId, deviceId);
            
            log.info("【账号{}】准备调用通用连接方法（Token将在注册成功后保存）...", accountId);
            
            // 调用通用连接方法
            boolean result = connectWebSocket(accountId, cookieStr, deviceId, accessToken, unb);
            
            log.info("【账号{}】连接结果={}", accountId, result);
            log.info("========== 手动Token启动流程结束 ==========");
            
            return result;

        } catch (Exception e) {
            log.error("【账号{}】使用手动Token启动WebSocket失败", accountId, e);
            return false;
        }
    }

    /**
     * 通用WebSocket连接方法
     */
    private boolean connectWebSocket(Long accountId, String cookieStr, String deviceId, String accessToken, String unb) throws Exception {
        try {
            final long connectionGeneration = stopAllGeneration.get();
            // 构建WebSocket请求头（参考Python的WEBSOCKET_HEADERS配置）
            Map<String, String> headers = new HashMap<>();
            headers.put("Cookie", cookieStr);
            headers.put("User-Agent", com.feijimiao.xianyuassistant.config.BrowserFingerprintProvider.userAgent());
            headers.put("Origin", "https://www.goofish.com");
            headers.put("Host", "wss-goofish.dingtalk.com");
            headers.put("Accept-Encoding", "gzip, deflate, br, zstd");
            headers.put("Accept-Language", "zh-CN,zh;q=0.9");
            headers.put("Cache-Control", "no-cache");
            headers.put("Pragma", "no-cache");
            headers.put("Connection", "Upgrade");
            headers.put("Upgrade", "websocket");

            // 创建WebSocket客户端（参考Python的_create_websocket_connection）
            URI serverUri = new URI(WEBSOCKET_URL);
            XianyuWebSocketClient client = new XianyuWebSocketClient(serverUri, headers,
                    String.valueOf(accountId), displayNameUtils, wsMessageExecutor);
            
            // 设置当前用户ID（从Cookie的unb字段获取）
            client.setMyUserId(unb);
            
            // 设置消息处理器
            client.setMessageHandler(messageHandler);
            
            // 设置注册成功回调（保存Token）
            final String finalAccessToken = accessToken;
            client.setOnRegistrationSuccess(() -> {
                log.info("【账号{}】注册成功回调被触发，开始保存Token到数据库", accountId);
                tokenService.saveToken(accountId, finalAccessToken);
                log.info("【账号{}】✅ Token已成功保存到数据库", accountId);
            });
            
            // 设置Token失效回调（自动重连）
            // 参考Python: Token失效时设置connection_restart_flag=True，关闭WebSocket触发重连
            client.setOnTokenExpired(() -> reconnectExecutor.execute(() -> {
                if (isFenced(connectionGeneration)) {
                    return;
                }
                log.warn("【账号{}】Token失效(401)，异步提交重连任务", accountId);
                if (!riskGuardService.isOperationAllowed(accountId, "WS_CONNECT")) {
                    forceStopForRiskControl(accountId, "Token失效时账号被风控拦截");
                    return;
                }
                connectionRestartFlags.put(accountId, true);
                refreshTokenAndReconnect(accountId, connectionGeneration);
            }));
            
            // 设置心跳响应回调（更新心跳响应时间）
            client.setOnHeartbeatResponse(() -> {
                updateHeartbeatResponseTime(accountId);
            });
            
            // 设置连接关闭回调（参考Python的finally块中重连逻辑）
            client.setOnConnectionClosed(() -> {
                log.warn("【账号{}】WebSocket连接被关闭，触发自动重连...", accountId);

                Boolean restartFlag = connectionRestartFlags.get(accountId);
                boolean isManualRestart = restartFlag != null && restartFlag;
                
                int delay = isManualRestart ? 0 : config.getReconnectDelay();
                scheduleReconnect(accountId, delay, isManualRestart, connectionGeneration);
            });

            // 连接WebSocket（参考Python的connect方法）
            log.info("正在连接WebSocket: {}", WEBSOCKET_URL);
            log.info("请求头(敏感字段已脱敏): {}", com.feijimiao.xianyuassistant.utils.SensitiveMaskUtils.maskHeaders(headers));
            
            boolean connected = client.connectBlocking(10, TimeUnit.SECONDS);
            
            if (connected) {
                webSocketClients.put(accountId, client);
                
                // 执行WebSocket初始化流程（参考Python的init方法）
                log.info("开始WebSocket初始化流程: accountId={}", accountId);
                initializer.initialize(client, accessToken, deviceId, String.valueOf(accountId));
                
                // 启动心跳任务
                startHeartbeat(accountId, client);
                
                log.info("WebSocket连接成功: accountId={}", accountId);
                log.info("连接状态: isOpen={}, isClosed={}", 
                        client.isOpen(), client.isClosed());
                
                // 记录操作日志
                operationLogService.log(accountId, 
                    OperationConstants.Type.CONNECT, 
                    OperationConstants.Module.WEBSOCKET,
                    "WebSocket连接成功", 
                    OperationConstants.Status.SUCCESS,
                    OperationConstants.TargetType.WEBSOCKET, 
                    String.valueOf(accountId),
                    null, null, null, null);
                
                return true;
            } else {
                log.error("WebSocket连接失败: accountId={}", accountId);
                log.error("连接状态: isOpen={}, isClosed={}", 
                        client.isOpen(), client.isClosed());
                
                // 记录操作日志
                operationLogService.log(accountId, 
                    OperationConstants.Type.CONNECT, 
                    OperationConstants.Module.WEBSOCKET,
                    "WebSocket连接失败", 
                    OperationConstants.Status.FAIL,
                    OperationConstants.TargetType.WEBSOCKET, 
                    String.valueOf(accountId),
                    null, null, null, null);
                
                return false;
            }
        } catch (Exception e) {
            log.error("连接WebSocket异常: accountId={}", accountId, e);
            
            // 记录操作日志
            operationLogService.log(accountId, 
                OperationConstants.Type.CONNECT, 
                OperationConstants.Module.WEBSOCKET,
                "WebSocket连接异常: " + e.getMessage(), 
                OperationConstants.Status.FAIL,
                OperationConstants.TargetType.WEBSOCKET, 
                String.valueOf(accountId),
                null, null, null, null);
            
            throw e;
        }
    }

    @Override
    public boolean stopWebSocket(Long accountId) {
        return withAccountLifecycleLock(accountId, () -> stopWebSocketInternal(accountId));
    }

    private boolean stopWebSocketInternal(Long accountId) {
        try {
            log.info("停止WebSocket连接: accountId={}", accountId);

            Future<?> reconnectTask = reconnectTasks.remove(accountId);
            if (reconnectTask != null) {
                reconnectTask.cancel(false);
            }
            reconnectAttemptCounts.remove(accountId);
            lastDisconnectNotifyTimes.remove(accountId);
            lastHeartbeatResponseTimes.remove(accountId);
            lastHeartbeatSendTimes.remove(accountId);
            lastTokenRefreshTimes.remove(accountId);
            connectionRestartFlags.remove(accountId);

            // 停止心跳任务
            stopHeartbeat(accountId);

            // 关闭WebSocket连接
            XianyuWebSocketClient client = webSocketClients.remove(accountId);
            if (client != null) {
                // 标记为主动关闭，防止onClose回调触发自动重连
                // 重连由调用方自行决定是否需要
                client.setIntentionalClose(true);
                client.close();
                log.info("WebSocket连接已关闭: accountId={}", accountId);
                
                // 记录操作日志
                operationLogService.log(accountId, 
                    OperationConstants.Type.DISCONNECT, 
                    OperationConstants.Module.WEBSOCKET,
                    "WebSocket连接已关闭", 
                    OperationConstants.Status.SUCCESS,
                    OperationConstants.TargetType.WEBSOCKET, 
                    String.valueOf(accountId),
                    null, null, null, null);
                
                return true;
            } else {
                log.warn("WebSocket连接不存在: accountId={}", accountId);
                return false;
            }

        } catch (Exception e) {
            log.error("停止WebSocket失败: accountId={}", accountId, e);
            return false;
        }
    }

    @Override
    public boolean isConnected(Long accountId) {
        XianyuWebSocketClient client = webSocketClients.get(accountId);
        return client != null && client.isConnected();
    }

    @Override
    public void stopAllWebSockets() {
        synchronized (stopAllLock) {
            stoppingAll = true;
            long fenceGeneration = stopAllGeneration.incrementAndGet();
            log.info("停止所有WebSocket连接并建立全局启动栅栏: generation={}", fenceGeneration);
            synchronized (startupTaskLock) {
                if (startupTask != null && !startupTask.isDone()) {
                    startupTask.cancel(true);
                }
            }

            java.util.Set<Long> accountIds = ConcurrentHashMap.newKeySet();
            accountIds.addAll(webSocketClients.keySet());
            accountIds.addAll(startsInFlight);
            accountIds.addAll(reconnectTasks.keySet());
            accountIds.addAll(tokenRefreshTasks.keySet());
            try {
                for (Long accountId : accountIds) {
                    stopWebSocket(accountId);
                }
            } finally {
                stoppingAll = false;
            }
        }
    }

    @Override
    public Map<Long, Boolean> getAllConnectionStates() {
        Map<Long, Boolean> states = new java.util.LinkedHashMap<>();
        webSocketClients.forEach((accountId, client) -> states.put(accountId, client != null && client.isConnected()));
        return states;
    }

    @Override
    public void forceStopForRiskControl(Long accountId, String reason) {
        if (accountId == null || accountId <= 0) {
            return;
        }
        withAccountLifecycleLock(accountId, () -> {
            log.warn("【账号{}】风控熔断，停止WebSocket并取消重连: {}", accountId, reason);
            stopWebSocketInternal(accountId);
            return true;
        });
    }

    @Override
    public void startAccountsStaggeredAsync(java.util.List<Long> accountIds) {
        startAccountsStaggeredAsync(accountIds, ignored -> { }, () -> { });
    }

    @Override
    public Future<?> startAccountsStaggeredAsync(java.util.List<Long> accountIds,
            java.util.function.Consumer<Long> onAccountProcessed, Runnable onComplete) {
        if (accountIds == null || accountIds.isEmpty()) {
            if (onComplete != null) {
                onComplete.run();
            }
            return CompletableFuture.completedFuture(null);
        }
        java.util.List<Long> accountSnapshot = accountIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (accountSnapshot.isEmpty()) {
            if (onComplete != null) {
                onComplete.run();
            }
            return CompletableFuture.completedFuture(null);
        }
        final long runGeneration = stopAllGeneration.get();
        final FutureTask<Void> task = new FutureTask<>(() -> {
            for (int index = 0; index < accountSnapshot.size(); index++) {
                Long accountId = accountSnapshot.get(index);
                if (Thread.currentThread().isInterrupted() || isFenced(runGeneration)) {
                    return null;
                }
                try {
                    if (stoppingAccounts.contains(accountId)) {
                        log.info("账号正在删除，跳过后台错峰启动: accountId={}", accountId);
                    } else if (riskGuardService.isOperationAllowed(accountId, "WS_CONNECT")) {
                        startWebSocketForGeneration(accountId, runGeneration);
                    } else {
                        log.info("账号风控状态禁止后台启动: accountId={}", accountId);
                    }
                } catch (Throwable e) {
                    log.warn("后台错峰启动单个账号失败，继续处理后续账号: accountId={}", accountId, e);
                } finally {
                    if (onAccountProcessed != null) {
                        try {
                            onAccountProcessed.accept(accountId);
                        } catch (Throwable e) {
                            log.warn("更新账号启动进度失败: accountId={}", accountId, e);
                        }
                    }
                }

                if (index < accountSnapshot.size() - 1) {
                    try {
                        Thread.sleep(nextStartupDelayMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
            }
            return null;
        }) {
            @Override
            protected void done() {
                synchronized (startupTaskLock) {
                    if (startupTask == this) {
                        startupTask = null;
                    }
                }
                if (!isCancelled() && !isFenced(runGeneration) && onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Throwable e) {
                        log.warn("完成账号启动后的回调失败", e);
                    }
                }
            }
        };

        synchronized (startupTaskLock) {
            if (stoppingAll) {
                task.cancel(false);
                return task;
            }
            if (startupTask != null && !startupTask.isDone()) {
                return startupTask;
            }
            startupTask = task;
            startupExecutor.execute(task);
        }
        return task;
    }

    long nextStartupDelayMillis() {
        return ThreadLocalRandom.current().nextLong(3_000L, 8_001L);
    }

    private boolean isFenced(long expectedGeneration) {
        return stoppingAll || stopAllGeneration.get() != expectedGeneration;
    }

    /**
     * 启动心跳任务
     * 增强功能：心跳超时检测（完全对齐Python逻辑）
     * 
     * Python心跳逻辑：
     * 1. 每隔heartbeat_interval秒发送一次心跳
     * 2. 检查上次心跳响应时间，如果超过(heartbeat_interval + heartbeat_timeout)则认为连接断开
     * 3. 心跳循环break后，外层while True循环会自动重连
     */
    private void startHeartbeat(Long accountId, XianyuWebSocketClient client) {
        long taskGeneration = stopAllGeneration.get();
        // 初始化心跳响应时间（秒级时间戳，对齐Python）
        long currentTime = System.currentTimeMillis() / 1000;
        lastHeartbeatResponseTimes.put(accountId, currentTime);
        lastHeartbeatSendTimes.put(accountId, currentTime);
        
        // 心跳发送任务（参考Python的heartbeat_loop）
        // 立即发送第一次心跳,防止连接空闲被关闭
        try {
            if (client.isConnected()) {
                client.sendHeartbeat();
                log.info("【账号{}】已发送初始心跳", accountId);
            }
        } catch (Exception e) {
            log.error("发送初始心跳失败: accountId={}", accountId, e);
        }
        
        // 参考Python: heartbeat_loop 中每1秒检查一次
        ScheduledFuture<?> heartbeatTask = heartbeatScheduler.scheduleAtFixedRate(
            () -> {
                try {
                    long now = System.currentTimeMillis() / 1000;
                    
                    // 参考Python: 每隔heartbeat_interval秒发送一次心跳
                    Long lastSendTime = lastHeartbeatSendTimes.get(accountId);
                    int heartbeatJitter = ThreadLocalRandom.current().nextInt(-2, 3);
                    long heartbeatInterval = Math.max(10, config.getHeartbeatInterval() + heartbeatJitter);
                    if (lastSendTime == null || now - lastSendTime >= heartbeatInterval) {
                        if (client.isConnected()) {
                            client.sendHeartbeat();
                            lastHeartbeatSendTimes.put(accountId, now);
                            log.debug("【账号{}】心跳已发送", accountId);
                        }
                    }
                    
                    // 参考Python: 检查上次心跳响应时间
                    // Python: if (current_time - self.last_heartbeat_response) > (self.heartbeat_interval + self.heartbeat_timeout):
                    Long lastResponseTime = lastHeartbeatResponseTimes.get(accountId);
                    if (lastResponseTime != null) {
                        long timeout = config.getHeartbeatInterval() + config.getHeartbeatTimeout();
                        
                        if (now - lastResponseTime > timeout) {
                            log.warn("【账号{}】心跳响应超时（{}秒无响应，超时阈值{}秒），连接可能已断开",
                                    accountId, now - lastResponseTime, timeout);
                            // 参考Python: heartbeat_loop break，触发外层重连
                            handleConnectionLost(accountId, taskGeneration);
                        }
                    }
                } catch (Exception e) {
                    log.error("【账号{}】心跳任务异常", accountId, e);
                }
            },
            1, 1, TimeUnit.SECONDS  // 参考Python: 每秒检查一次
        );
        
        heartbeatTasks.put(accountId, heartbeatTask);
        log.info("心跳任务已启动: accountId={}, 心跳间隔{}秒, 超时阈值{}+{}秒", 
                accountId, config.getHeartbeatInterval(), config.getHeartbeatInterval(), config.getHeartbeatTimeout());
        
        // 启动Token自动刷新任务（参考Python的token_refresh_loop）
        startTokenRefresh(accountId);
    }
    
    /**
     * 启动Token自动刷新任务
     * 参考Python的token_refresh_loop方法
     * 
     * Python逻辑：
     * 1. 每分钟检查一次
     * 2. 当 current_time - last_token_refresh_time >= token_refresh_interval 时刷新Token
     * 3. Token刷新成功后，设置connection_restart_flag=True，关闭WebSocket触发重连
     * 4. Token刷新失败后，在token_retry_interval秒后重试
     * 
     * 关键修复：
     * - 记录Token获取时间（而非刷新时间），确保1小时后刷新
     * - Token有效期20小时，但每1小时主动刷新一次，保持连接活跃
     */
    private void startTokenRefresh(Long accountId) {
        long taskGeneration = stopAllGeneration.get();
        // 初始化Token刷新时间为当前时间（秒级时间戳）
        long currentTime = System.currentTimeMillis() / 1000;
        lastTokenRefreshTimes.put(accountId, currentTime);
        
        log.info("【账号{}】Token刷新任务已启动: 刷新间隔{}秒({}小时), 首次刷新将在{}小时后", 
                accountId, config.getTokenRefreshInterval(), 
                config.getTokenRefreshInterval() / 3600,
                config.getTokenRefreshInterval() / 3600);
        
        // Token刷新任务（每分钟检查一次，参考Python）
        ScheduledFuture<?> tokenRefreshTask = tokenRefreshScheduler.scheduleAtFixedRate(
            () -> {
                try {
                    if (isFenced(taskGeneration) || stoppingAccounts.contains(accountId)) {
                        return;
                    }
                    Long lastRefreshTime = lastTokenRefreshTimes.get(accountId);
                    if (lastRefreshTime == null) {
                        return;
                    }
                    
                    long now = System.currentTimeMillis() / 1000;
                    long elapsedSeconds = now - lastRefreshTime;
                    
                    // 参考Python: 检查是否需要刷新Token（每1小时刷新一次）
                    if (elapsedSeconds >= config.getTokenRefreshInterval()) {
                        long elapsedHours = elapsedSeconds / 3600;
                        log.info("【账号{}】Token已使用{}小时（刷新间隔{}小时），准备刷新并重连...", 
                                accountId, elapsedHours, config.getTokenRefreshInterval() / 3600);
                        
                        // 参考Python: 设置连接重启标志
                        connectionRestartFlags.put(accountId, true);
                        
                        // 参考Python: 刷新Token并重连（成功后关闭旧连接）
                        refreshTokenAndReconnect(accountId, taskGeneration);
                    } else {
                        // 每10分钟打印一次剩余时间（避免日志过多）
                        if (elapsedSeconds % 600 == 0) {
                            long remainingSeconds = config.getTokenRefreshInterval() - elapsedSeconds;
                            log.debug("【账号{}】Token刷新倒计时: 还有{}分钟", accountId, remainingSeconds / 60);
                        }
                    }
                } catch (Exception e) {
                    log.error("【账号{}】Token刷新检查失败", accountId, e);
                }
            },
            60, 60, TimeUnit.SECONDS  // 参考Python: 每分钟检查一次
        );
        
        tokenRefreshTasks.put(accountId, tokenRefreshTask);
    }
    
    /**
     * 刷新Token并重连
     * 参考Python的refresh_token和重连逻辑
     * 
     * Python逻辑：
     * 1. 刷新Token
     * 2. 设置connection_restart_flag = True
     * 3. 关闭当前WebSocket连接（触发重连）
     * 4. Token刷新失败时，在token_retry_interval后重试
     */
    private void refreshTokenAndReconnect(Long accountId) {
        refreshTokenAndReconnect(accountId, stopAllGeneration.get());
    }

    private void refreshTokenAndReconnect(Long accountId, long expectedGeneration) {
        if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
            return;
        }
        withAccountLifecycleLock(accountId, () -> {
            if (!isFenced(expectedGeneration) && !stoppingAccounts.contains(accountId)) {
                refreshTokenAndReconnectLocked(accountId, expectedGeneration);
            }
            return true;
        });
    }

    private void refreshTokenAndReconnectLocked(Long accountId, long expectedGeneration) {
        try {
            if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
                log.info("账号处于删除或全局停止期间，跳过Token刷新与重连: accountId={}", accountId);
                return;
            }
            if (!riskGuardService.isOperationAllowed(accountId, "WS_CONNECT")) {
                forceStopForRiskControl(accountId, "Token续期时账号处于风控拦截状态");
                return;
            }
            log.info("【账号{}】开始刷新Token并重连...", accountId);
            
            // 参考Python: 刷新Token前先从数据库重新加载最新Cookie
            // 避免使用过期的Cookie导致刷新必然失败
            try {
                if (cookieRefreshService != null) {
                    log.info("【账号{}】刷新Token前先检查Cookie登录状态...", accountId);
                    // 使用静默检查，不记录操作日志（避免频繁记录）
                    boolean cookieOk = cookieRefreshService.checkLoginStatusQuietly(accountId);
                    if (!cookieOk) {
                        log.warn("【账号{}】Cookie已失效(hasLogin)，触发浏览器兜底刷新Cookie（对齐Python的_refresh_cookies_via_browser）...", accountId);
                        boolean browserRefreshOk = cookieRefreshService.refreshCookie(accountId);
                        if (browserRefreshOk) {
                            log.info("【账号{}】浏览器兜底刷新Cookie成功，继续重连", accountId);
                        } else {
                            log.error("【账号{}】hasLogin和浏览器兜底刷新Cookie均失败，Cookie可能已彻底过期", accountId);
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("【账号{}】刷新Token前Cookie检查/兜底刷新异常，继续尝试重连: {}", accountId, e.getMessage());
            }
            
            // 停止当前连接
            stopWebSocket(accountId);
            
            // 清除旧Token
            tokenService.clearToken(accountId);
            
            // 重新启动连接（会自动获取新Token）
            boolean success = startWebSocketForGeneration(accountId, expectedGeneration);
            
            if (success) {
                // 更新Token刷新时间
                lastTokenRefreshTimes.put(accountId, System.currentTimeMillis() / 1000);
                // 重置重连计数
                AtomicInteger attemptCount = reconnectAttemptCounts.get(accountId);
                if (attemptCount != null) {
                    attemptCount.set(0);
                }
                log.info("【账号{}】✅ Token刷新并重连成功", accountId);
            } else {
                log.error("【账号{}】❌ Token刷新并重连失败，将在{}秒后重试", 
                        accountId, config.getTokenRetryInterval());
                
                // 参考Python: Token刷新失败后，在token_retry_interval后重试
                reconnectExecutor.schedule(() -> {
                    if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
                        return;
                    }
                    log.info("【账号{}】Token刷新重试间隔已到，开始重试...", accountId);
                    refreshTokenAndReconnect(accountId, expectedGeneration);
                }, config.getTokenRetryInterval(), TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.error("【账号{}】Token刷新并重连异常，将在{}秒后重试", 
                    accountId, config.getTokenRetryInterval(), e);
            
            // 参考Python: 异常后也要重试
            reconnectExecutor.schedule(() -> {
                if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
                    return;
                }
                log.info("【账号{}】Token刷新重试间隔已到，开始重试...", accountId);
                refreshTokenAndReconnect(accountId, expectedGeneration);
            }, config.getTokenRetryInterval(), TimeUnit.SECONDS);
        }
    }
    
    /**
     * 处理连接丢失
     * 参考Python的连接重连逻辑
     */
    private void handleConnectionLost(Long accountId) {
        log.warn("【账号{}】检测到连接丢失（心跳超时），准备重连...", accountId);
        scheduleReconnect(accountId, config.getReconnectDelay(), false);
    }

    private void handleConnectionLost(Long accountId, long expectedGeneration) {
        log.warn("【账号{}】检测到连接丢失（心跳超时），准备重连...", accountId);
        scheduleReconnect(accountId, config.getReconnectDelay(), false, expectedGeneration);
    }
    
    /**
     * 调度重连任务
     * 参考Python的main()方法中while True无限重连循环
     * 
     * 关键改进（对齐Python逻辑）：
     * 1. 防止重复重连：同一账号同时只有一个重连任务
     * 2. 指数退避：重连失败后延迟逐渐增加
     * 3. 重连成功后重置计数
     * 
     * @param accountId 账号ID
     * @param delaySeconds 延迟秒数
     * @param isManualRestart 是否主动重启（Token刷新等）
     */
    private void scheduleReconnect(Long accountId, int delaySeconds, boolean isManualRestart) {
        scheduleReconnect(accountId, delaySeconds, isManualRestart, stopAllGeneration.get());
    }

    private void scheduleReconnect(Long accountId, int delaySeconds, boolean isManualRestart, long expectedGeneration) {
        if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
            log.info("账号正在删除，跳过重连调度: accountId={}", accountId);
            return;
        }
        if (!riskGuardService.isOperationAllowed(accountId, "WS_CONNECT")) {
            forceStopForRiskControl(accountId, "风控状态禁止WebSocket重连");
            return;
        }
        // 取消已有的重连任务（防止重复）
        Future<?> existingTask = reconnectTasks.get(accountId);
        if (existingTask != null && !existingTask.isDone()) {
            log.debug("【账号{}】已有重连任务在执行，跳过", accountId);
            return;
        }
        
        // 重置重启标志
        if (isManualRestart) {
            connectionRestartFlags.put(accountId, false);
        }
        
        // 获取/初始化重连次数
        AtomicInteger attemptCount = reconnectAttemptCounts.computeIfAbsent(accountId, k -> new AtomicInteger(0));
        
        // 参考Python: 无限重连，但使用指数退避
        int currentAttempt = attemptCount.incrementAndGet();
        // 指数退避: 5s, 10s, 20s, 40s, 60s, 60s, ... 最大60秒
        int actualDelay = isManualRestart ? delaySeconds : 
                Math.min(delaySeconds * (int) Math.pow(2, Math.min(currentAttempt - 1, 4)), 60);
        
        log.info("【账号{}】计划{}秒后执行重连（第{}次尝试）...", accountId, actualDelay, currentAttempt);
        
        ScheduledFuture<?> reconnectTask = reconnectExecutor.schedule(() -> {
            try {
                if (isFenced(expectedGeneration) || stoppingAccounts.contains(accountId)) {
                    reconnectTasks.remove(accountId);
                    return;
                }
                reconnectTasks.remove(accountId);
                
                // 停止当前连接和心跳
                stopWebSocket(accountId);
                
                // 参考Python: 重连前先刷新Cookie（hasLogin保活）
                try {
                    if (cookieRefreshService != null) {
                        log.info("【账号{}】重连前先检查Cookie登录状态...", accountId);
                        // 使用静默检查，不记录操作日志（避免频繁记录）
                        boolean cookieOk = cookieRefreshService.checkLoginStatusQuietly(accountId);
                        if (!cookieOk) {
                            log.warn("【账号{}】Cookie已失效(hasLogin)，重连前触发浏览器兜底刷新Cookie（对齐Python）...", accountId);
                            boolean browserRefreshOk = cookieRefreshService.refreshCookie(accountId);
                            if (browserRefreshOk) {
                                log.info("【账号{}】浏览器兜底刷新Cookie成功，继续重连", accountId);
                            } else {
                                log.error("【账号{}】hasLogin和浏览器兜底刷新Cookie均失败，重连可能失败", accountId);
                            }
                        }
                    }
                } catch (Exception e) {
                    log.warn("【账号{}】重连前Cookie检查/兜底刷新异常，继续尝试重连: {}", accountId, e.getMessage());
                }
                
                // 重新启动连接
                boolean success = startWebSocketForGeneration(accountId, expectedGeneration);
                
                if (success) {
                    // 重连成功，重置计数
                    attemptCount.set(0);
                    log.info("【账号{}】✅ 重连成功", accountId);
                    
                    operationLogService.log(accountId, 
                        OperationConstants.Type.RECONNECT, 
                        OperationConstants.Module.WEBSOCKET,
                        isManualRestart ? "主动重启连接成功" : "异常断开后重连成功", 
                        OperationConstants.Status.SUCCESS,
                        OperationConstants.TargetType.WEBSOCKET, 
                        String.valueOf(accountId),
                        null, null, null, null);
                } else {
                    log.error("【账号{}】❌ 重连失败（第{}次），将继续尝试...", accountId, currentAttempt);
                    
                    operationLogService.log(accountId, 
                        OperationConstants.Type.RECONNECT, 
                        OperationConstants.Module.WEBSOCKET,
                        "重连失败（第" + currentAttempt + "次）", 
                        OperationConstants.Status.FAIL,
                        OperationConstants.TargetType.WEBSOCKET, 
                        String.valueOf(accountId),
                        null, null, null, null);
                    
                    // 重连失败达到阈值时触发邮件通知
                    if (currentAttempt >= RECONNECT_NOTIFY_THRESHOLD) {
                        triggerWsDisconnectNotify(accountId);
                    }
                    
                    // 参考Python: 重连失败后继续尝试（while True循环）
                    scheduleReconnect(accountId, config.getReconnectDelay(), false, expectedGeneration);
                }
            } catch (Exception e) {
                log.error("【账号{}】重连异常，将继续尝试...", accountId, e);
                scheduleReconnect(accountId, config.getReconnectDelay(), false, expectedGeneration);
            }
        }, actualDelay, TimeUnit.SECONDS);
        
        reconnectTasks.put(accountId, reconnectTask);
    }
    
    /**
     * 更新心跳响应时间
     * 由消息处理器调用
     */
    public void updateHeartbeatResponseTime(Long accountId) {
        lastHeartbeatResponseTimes.put(accountId, System.currentTimeMillis() / 1000);
    }

    /**
     * 停止心跳任务
     */
    private void stopHeartbeat(Long accountId) {
        // 停止心跳任务
        ScheduledFuture<?> heartbeatTask = heartbeatTasks.remove(accountId);
        if (heartbeatTask != null) {
            heartbeatTask.cancel(false);
            log.info("心跳任务已停止: accountId={}", accountId);
        }
        
        // 停止Token刷新任务
        ScheduledFuture<?> tokenRefreshTask = tokenRefreshTasks.remove(accountId);
        if (tokenRefreshTask != null) {
            tokenRefreshTask.cancel(false);
            log.info("Token刷新任务已停止: accountId={}", accountId);
        }
        
        // 取消重连任务
        Future<?> reconnectTask = reconnectTasks.remove(accountId);
        if (reconnectTask != null) {
            reconnectTask.cancel(false);
            log.info("重连任务已取消: accountId={}", accountId);
        }
        
        // 清理状态
        lastHeartbeatResponseTimes.remove(accountId);
        lastHeartbeatSendTimes.remove(accountId);
        lastTokenRefreshTimes.remove(accountId);
        connectionRestartFlags.remove(accountId);
    }

    @Override
    public boolean sendMessage(Long accountId, String cid, String toId, String text) {
        try {
            log.info("发送消息: accountId={}, cid={}, toId={}, textLength={}", accountId, cid, toId,
                    text == null ? 0 : text.length());
            
            // 获取WebSocket客户端
            XianyuWebSocketClient client = webSocketClients.get(accountId);
            if (client == null) {
                log.error("WebSocket客户端不存在: accountId={}", accountId);
                return false;
            }
            
            if (!client.isConnected()) {
                log.error("WebSocket未连接: accountId={}", accountId);
                return false;
            }
            
            // 发送消息
            client.sendMessage(cid, toId, text);
            return true;
            
        } catch (Exception e) {
            log.error("发送消息失败: accountId={}, cid={}, toId={}", accountId, cid, toId, e);
            return false;
        }
    }

    @Override
    public boolean sendMessageWithResult(Long accountId, String cid, String toId, String text) {
        return sendMessageAwaitAck(accountId, cid, toId, text) == WsSendStatus.ACK_OK;
    }

    @Override
    public WsSendStatus sendMessageAwaitAck(Long accountId, String cid, String toId, String text) {
        try {
            log.info("发送消息(等待ACK): accountId={}, cid={}, toId={}, textLength={}", accountId, cid, toId,
                    text == null ? 0 : text.length());
            
            XianyuWebSocketClient client = webSocketClients.get(accountId);
            if (client == null) {
                log.error("WebSocket客户端不存在: accountId={}", accountId);
                return WsSendStatus.NOT_CONNECTED;
            }
            
            if (!client.isConnected()) {
                log.error("WebSocket未连接: accountId={}", accountId);
                return WsSendStatus.NOT_CONNECTED;
            }
            
            return client.sendMessageAwaitAck(cid, toId, text);
            
        } catch (Exception e) {
            log.error("发送消息失败: accountId={}, cid={}, toId={}", accountId, cid, toId, e);
            return WsSendStatus.ACK_FAIL;
        }
    }

    @Override
    public void completePendingResponse(Long accountId, String mid, int code) {
        XianyuWebSocketClient client = webSocketClients.get(accountId);
        if (client != null) {
            client.completePendingResponse(mid, code);
        }
    }
    
    @Override
    public boolean sendImageMessage(Long accountId, String cid, String toId, String imageUrl, int width, int height) {
        try {
            log.info("发送图片消息: accountId={}, cid={}, toId={}, size={}x{}",
                    accountId, cid, toId, width, height);
            
            XianyuWebSocketClient client = webSocketClients.get(accountId);
            if (client == null) {
                log.error("WebSocket客户端不存在: accountId={}", accountId);
                return false;
            }
            
            if (!client.isConnected()) {
                log.error("WebSocket未连接: accountId={}", accountId);
                return false;
            }
            
            client.sendImageMessage(cid, toId, imageUrl, width, height);
            return true;
            
        } catch (Exception e) {
            log.error("发送图片消息失败: accountId={}, cid={}, toId={}", accountId, cid, toId, e);
            return false;
        }
    }

    @Override
    public boolean sendImageMessageWithResult(Long accountId, String cid, String toId, String imageUrl, int width, int height) {
        return sendImageMessageAwaitAck(accountId, cid, toId, imageUrl, width, height) == WsSendStatus.ACK_OK;
    }

    @Override
    public WsSendStatus sendImageMessageAwaitAck(Long accountId, String cid, String toId, String imageUrl, int width, int height) {
        try {
            log.info("发送图片消息(等待ACK): accountId={}, cid={}, toId={}, size={}x{}",
                    accountId, cid, toId, width, height);

            XianyuWebSocketClient client = webSocketClients.get(accountId);
            if (client == null) {
                log.error("WebSocket客户端不存在: accountId={}", accountId);
                return WsSendStatus.NOT_CONNECTED;
            }

            if (!client.isConnected()) {
                log.error("WebSocket未连接: accountId={}", accountId);
                return WsSendStatus.NOT_CONNECTED;
            }

            return client.sendImageMessageAwaitAck(cid, toId, imageUrl, width, height);

        } catch (Exception e) {
            log.error("发送图片消息失败: accountId={}, cid={}, toId={}", accountId, cid, toId, e);
            return WsSendStatus.ACK_FAIL;
        }
    }

    /**
     * 应用关闭时清理资源
     */
    @PreDestroy
    public void cleanup() {
        log.info("应用关闭，清理WebSocket资源");
        stopAllWebSockets();
        shutdownGracefully(startupExecutor);
        shutdownGracefully(heartbeatScheduler);
        shutdownGracefully(tokenRefreshScheduler);
        shutdownGracefully(reconnectExecutor);
        shutdownGracefully(wsMessageExecutor);
    }

    private boolean withAccountLifecycleLock(Long accountId, BooleanSupplier action) {
        if (accountId == null || accountId <= 0) {
            return false;
        }
        ReentrantLock lifecycleLock = accountLifecycleLocks.computeIfAbsent(accountId, ignored -> new ReentrantLock());
        lifecycleLock.lock();
        try {
            return action.getAsBoolean();
        } finally {
            lifecycleLock.unlock();
        }
    }

    private void shutdownGracefully(ExecutorService executor) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void triggerWsDisconnectNotify(Long accountId) {
        try {
            if (emailNotifyService == null || !emailNotifyService.isWsDisconnectNotifyEnabled()) {
                return;
            }
            // 防抖：10分钟内只发送一次
            Long lastNotifyTime = lastDisconnectNotifyTimes.get(accountId);
            long now = System.currentTimeMillis();
            if (lastNotifyTime != null && (now - lastNotifyTime) < NOTIFY_INTERVAL_MS) {
                log.debug("【账号{}】邮件通知防抖中，跳过本次发送", accountId);
                return;
            }
            lastDisconnectNotifyTimes.put(accountId, now);

            String accountNote = "";
            try {
                com.feijimiao.xianyuassistant.entity.XianyuAccount account = xianyuAccountMapper.selectById(accountId);
                if (account != null) {
                    accountNote = account.getAccountNote() != null ? account.getAccountNote() : "";
                }
            } catch (Exception e) {
                log.debug("获取账号备注失败: {}", e.getMessage());
            }
            emailNotifyService.sendWsDisconnectNotifyEmail(accountId, accountNote);
        } catch (Exception e) {
            log.warn("触发WebSocket断开连接邮件通知异常: {}", e.getMessage());
        }
    }
}
