package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.config.PlaywrightManager;
import com.feijimiao.xianyuassistant.config.WebSocketConfig;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuCookie;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper;
import com.feijimiao.xianyuassistant.service.CookieRefreshService;
import com.feijimiao.xianyuassistant.service.OperationLogService;
import com.feijimiao.xianyuassistant.service.TokenRefreshService;
import com.feijimiao.xianyuassistant.service.WebSocketTokenService;
import com.feijimiao.xianyuassistant.utils.SessionCookieJar;
import com.feijimiao.xianyuassistant.utils.XianyuSignUtils;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Token刷新服务实现
 *
 * <p>功能：</p>
 * <ul>
 *   <li>定期刷新_m_h5_tk token（15-20分钟随机间隔，作为兜底机制）</li>
 *   <li>定期Cookie保活检查（15-20分钟随机间隔）</li>
 *   <li>定期刷新websocket_token（每分钟检查，1小时刷新）</li>
 *   <li>监控token过期时间</li>
 *   <li>自动重新获取过期的token</li>
 * </ul>
 *
 * <p>优化策略（参考Python实现）：</p>
 * <ul>
 *   <li>Python采用"按需刷新"策略：只在token获取失败时才调用hasLogin</li>
 *   <li>Java保留按需刷新，并增加15-20分钟的随机兜底刷新，避免固定节奏</li>
 *   <li>主要依赖token刷新失败时的自动重试机制来触发hasLogin</li>
 *   <li>WebSocket token保持每分钟检查，1小时刷新的策略</li>
 * </ul>
 */
@Slf4j
@Service
public class TokenRefreshServiceImpl implements TokenRefreshService {

    private static final long ONE_MINUTE_MS = 60 * 1000L;

    @Autowired
    private XianyuAccountMapper accountMapper;

    @Autowired
    private XianyuCookieMapper cookieMapper;

    @Autowired
    private WebSocketTokenService webSocketTokenService;

    @Autowired
    private OperationLogService operationLogService;

    @Autowired
    private CookieRefreshService cookieRefreshService;

    @Autowired
    private WebSocketConfig webSocketConfig;

    @Autowired
    private PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private com.feijimiao.xianyuassistant.service.EmailNotifyService emailNotifyService;

    @Autowired
    @Lazy
    private com.feijimiao.xianyuassistant.service.AccountRiskGuardService riskGuardService;

    @Autowired
    private com.feijimiao.xianyuassistant.service.AccountMtopPacer accountMtopPacer;

    private volatile long nextCookieKeepAliveTime = 0;

    @PostConstruct
    public void initRefreshSchedules() {
        scheduleNextCookieKeepAlive();
    }

    private long randomRefreshDelayMinutes() {
        int minMinutes = Math.max(1, webSocketConfig.getCredentialRefreshMinMinutes());
        int maxMinutes = Math.max(minMinutes, webSocketConfig.getCredentialRefreshMaxMinutes());
        return ThreadLocalRandom.current().nextLong(minMinutes, maxMinutes + 1L);
    }

    private void scheduleNextCookieKeepAlive() {
        long delayMinutes = randomRefreshDelayMinutes();
        nextCookieKeepAliveTime = System.currentTimeMillis() + delayMinutes * ONE_MINUTE_MS;
        log.info("📅 下次Cookie保活检查将在 {} 分钟后执行", delayMinutes);
    }
    
    /**
     * 闲鱼API地址（用于刷新_m_h5_tk）
     */
    private static final String API_H5_TK = "https://h5api.m.goofish.com/h5/mtop.gaia.nodejs.gaia.idle.data.gw.v2.index.get/1.0/";
    
    /**
     * 刷新_m_h5_tk token
     * 通过调用闲鱼API，服务器会返回新的_m_h5_tk
     * 
     * 参考Python逻辑：
     * 1. 调用H5 API获取新的_m_h5_tk
     * 2. 如果失败，重试最多2次
     * 3. 重试失败后，调用hasLogin刷新Cookie
     * 4. hasLogin成功后，重新尝试获取_m_h5_tk
     */
    @Override
    public boolean refreshMh5tkToken(Long accountId) {
        return refreshMh5tkTokenWithRetry(accountId, 0, false);
    }
    
    /**
     * 刷新_m_h5_tk token（带重试机制）
     * 参考Python XianyuApis.get_token的重试逻辑
     * 
     * @param accountId 账号ID
     * @param retryCount 当前重试次数
     * @param hasLoginAttempted 是否已经尝试过hasLogin刷新
     * @return 是否成功
     */
    private boolean refreshMh5tkTokenWithRetry(Long accountId, int retryCount, boolean hasLoginAttempted) {
        try {
            if (!riskGuardService.isOperationAllowed(accountId, "TOKEN_RENEW")) {
                log.warn("【账号{}】风控或会话冷却中，跳过_m_h5_tk刷新", accountId);
                return false;
            }
            log.info("【账号{}】开始刷新_m_h5_tk token... (重试次数: {})", accountId, retryCount);

            XianyuCookie cookie = cookieMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<XianyuCookie>()
                            .eq(XianyuCookie::getXianyuAccountId, accountId)
                            .orderByDesc(XianyuCookie::getCreatedTime)
                            .last("LIMIT 1")
            );
            if (cookie == null || cookie.getCookieText() == null) {
                log.warn("【账号{}】未找到Cookie，无法刷新token", accountId);
                return false;
            }

            String oldCookieStr = cookie.getCookieText();
            SessionCookieJar cookieJar = new SessionCookieJar(oldCookieStr);

            accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId),
                    com.feijimiao.xianyuassistant.service.AccountMtopPacer.PacingTier.BACKGROUND);

            Request request = new Request.Builder()
                    .url(API_H5_TK)
                    .header("User-Agent", com.feijimiao.xianyuassistant.config.BrowserFingerprintProvider.userAgent())
                    .header("Referer", "https://market.m.goofish.com/")
                    .get()
                    .build();

            OkHttpClient okHttpClient = cookieJar.createHttpClient();

            try (Response response = okHttpClient.newCall(request).execute()) {
                String newCookieStr = cookieJar.getCookieString();
                Map<String, String> newCookies = XianyuSignUtils.parseCookies(newCookieStr);
                String newMh5tk = newCookies.get("_m_h5_tk");

                if (newMh5tk != null && !newMh5tk.isEmpty()) {
                    Map<String, String> oldCookies = XianyuSignUtils.parseCookies(oldCookieStr);
                    String oldMh5tk = oldCookies.get("_m_h5_tk");
                    boolean mh5tkChanged = !newMh5tk.equals(oldMh5tk);

                    if (mh5tkChanged) {
                        cookie.setCookieText(newCookieStr);
                        cookie.setMH5Tk(newMh5tk);
                        cookieMapper.updateById(cookie);
                        riskGuardService.recordSuccess(accountId, "TOKEN_RENEW");

                        log.info("【账号{}】✅ _m_h5_tk token刷新成功，长度={}", accountId, newMh5tk.length());

                        operationLogService.log(accountId,
                            com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                            com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                            "_m_h5_tk Token刷新成功（通过SessionCookieJar自动吸收Set-Cookie）",
                            com.feijimiao.xianyuassistant.constants.OperationConstants.Status.SUCCESS,
                            com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                            String.valueOf(accountId),
                            null, null, null, null);

                        return true;
                    } else {
                        riskGuardService.recordSuccess(accountId, "TOKEN_RENEW");
                        log.info("【账号{}】_m_h5_tk未变化，Token仍然有效", accountId);
                        return true;
                    }
                }

                log.warn("【账号{}】⚠️ 响应中未包含新的_m_h5_tk", accountId);
                return handleMh5tkRefreshFailure(accountId, retryCount, hasLoginAttempted, "响应中未包含新Token");
            }

        } catch (Exception e) {
            log.error("【账号{}】刷新_m_h5_tk token失败", accountId, e);
            riskGuardService.recordFailure(accountId, "TOKEN_RENEW", "TOKEN_REFRESH_FAILURE",
                    "_m_h5_tk刷新请求异常", null);
            return handleMh5tkRefreshFailure(accountId, retryCount, hasLoginAttempted, "异常: " + e.getMessage());
        }
    }
    
    /**
     * 处理_m_h5_tk刷新失败的情况
     * 参考Python XianyuApis.get_token的失败处理逻辑
     * 
     * @param accountId 账号ID
     * @param retryCount 当前重试次数
     * @param hasLoginAttempted 是否已经尝试过hasLogin刷新
     * @param reason 失败原因
     * @return 是否成功
     */
    private boolean handleMh5tkRefreshFailure(Long accountId, int retryCount, boolean hasLoginAttempted, String reason) {
        // 参考Python: retry_count < 2 时直接重试
        if (retryCount < 2) {
            log.warn("【账号{}】_m_h5_tk刷新失败({})，准备重试... (重试次数: {}/2)",
                    accountId, reason, retryCount + 1);

            try {
                // 随机间隔500-1500ms，避免固定间隔被识别为机器人
                long randomInterval = 500 + new java.util.Random().nextLong(1001);
                Thread.sleep(randomInterval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            return refreshMh5tkTokenWithRetry(accountId, retryCount + 1, hasLoginAttempted);
        }
        
        // 如果已经尝试过hasLogin，不再重试，直接返回失败
        if (hasLoginAttempted) {
            log.error("【账号{}】已尝试过hasLogin刷新但仍失败，Cookie可能已彻底过期", accountId);
            
            // 更新Cookie状态为过期
            cookieMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<XianyuCookie>()
                            .eq(XianyuCookie::getXianyuAccountId, accountId)
                            .set(XianyuCookie::getCookieStatus, 2)
            );
            
            // 记录操作日志
            operationLogService.log(accountId,
                com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                "_m_h5_tk Token刷新失败：hasLogin后仍无法获取",
                com.feijimiao.xianyuassistant.constants.OperationConstants.Status.FAIL,
                com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                String.valueOf(accountId),
                null, null, "hasLogin后仍无法获取Token", null);
            
            return false;
        }
        
        // 参考Python: retry_count >= 2 时，调用hasLogin刷新Cookie后重试
        log.warn("【账号{}】_m_h5_tk刷新重试已达上限，尝试通过hasLogin刷新Cookie...", accountId);
        return refreshMh5tkViaHasLogin(accountId, 0);
    }
    
    /**
     * 通过hasLogin刷新Cookie后重新获取_m_h5_tk
     * 参考Python: get_token中retry_count >= 2时的逻辑
     * 
     * @param accountId 账号ID
     * @param hasLoginRetryCount hasLogin重试次数
     * @return 是否成功
     */
    private boolean refreshMh5tkViaHasLogin(Long accountId, int hasLoginRetryCount) {
        if (hasLoginRetryCount >= 2) {
            log.error("【账号{}】hasLogin刷新重试次数已达上限，Cookie已彻底过期", accountId);
            riskGuardService.recordSessionExpired(accountId, "TOKEN_RENEW", "hasLogin刷新重试次数已达上限");
            
            // 更新Cookie状态为过期
            cookieMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<XianyuCookie>()
                            .eq(XianyuCookie::getXianyuAccountId, accountId)
                            .set(XianyuCookie::getCookieStatus, 2)
            );
            
            // 记录操作日志
            operationLogService.log(accountId,
                com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                "_m_h5_tk Token刷新失败：Cookie过期且自动刷新失败",
                com.feijimiao.xianyuassistant.constants.OperationConstants.Status.FAIL,
                com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                String.valueOf(accountId),
                null, null, "Cookie过期且自动刷新失败", null);
            
            return false;
        }
        
        log.info("【账号{}】开始通过hasLogin刷新Cookie... (重试次数: {}/2)", 
                accountId, hasLoginRetryCount);
        
        try {
            // 调用CookieRefreshService的checkLoginStatus方法（即hasLogin）
            boolean refreshSuccess = cookieRefreshService.checkLoginStatus(accountId);
            
            if (refreshSuccess) {
                log.info("【账号{}】hasLogin成功，登录态有效，准备重新获取_m_h5_tk（重置重试计数）", accountId);

                try {
                    // 随机间隔500-1500ms，避免固定间隔被识别为机器人
                    long randomInterval = 500 + new java.util.Random().nextLong(1001);
                    Thread.sleep(randomInterval);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }

                // 重置retryCount为0，重新开始获取_m_h5_tk流程
                // 标记hasLoginAttempted=true，防止无限循环
                return refreshMh5tkTokenWithRetry(accountId, 0, true);
            } else {
                log.warn("【账号{}】hasLogin失败", accountId);
            }
        } catch (com.feijimiao.xianyuassistant.exception.CaptchaRequiredException e) {
            log.warn("【账号{}】hasLogin后继续刷新Token时触发滑块验证，停止自动重试，等待人工处理", accountId);
            throw e;
        } catch (com.feijimiao.xianyuassistant.exception.CookieExpiredException e) {
            throw e;
        } catch (Exception e) {
            log.error("【账号{}】hasLogin刷新过程发生异常", accountId, e);
        }
        
        // hasLogin失败，重试
        return refreshMh5tkViaHasLogin(accountId, hasLoginRetryCount + 1);
    }
    
    /**
     * 刷新WebSocket token
     */
    @Override
    public boolean refreshWebSocketToken(Long accountId) {
        try {
            log.info("【账号{}】开始刷新WebSocket token...", accountId);
            
            // 调用WebSocketTokenService重新获取token
            String newToken = webSocketTokenService.refreshToken(accountId);
            
            if (newToken != null && !newToken.isEmpty()) {
                log.info("【账号{}】✅ WebSocket token刷新成功", accountId);
                return true;
            } else {
                log.warn("【账号{}】⚠️ WebSocket token刷新失败", accountId);
                return false;
            }
            
        } catch (Exception e) {
            log.error("【账号{}】刷新WebSocket token失败", accountId, e);
            return false;
        }
    }
    
    /**
     * 检查token是否需要刷新
     */
    @Override
    public boolean needsRefresh(Long accountId) {
        try {
            XianyuCookie cookie = cookieMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<XianyuCookie>()
                            .eq(XianyuCookie::getXianyuAccountId, accountId)
                            .orderByDesc(XianyuCookie::getCreatedTime)
                            .last("LIMIT 1")
            );
            if (cookie == null) {
                return false;
            }
            
            // 检查WebSocket token是否即将过期（提前1小时刷新）
            if (cookie.getTokenExpireTime() != null) {
                long currentTime = System.currentTimeMillis();
                long expireTime = cookie.getTokenExpireTime();
                long oneHour = 60 * 60 * 1000;
                
                if (expireTime - currentTime < oneHour) {
                    log.info("【账号{}】WebSocket token即将过期，需要刷新", accountId);
                    return true;
                }
            }
            
            // _m_h5_tk没有明确的过期时间，建议每2小时刷新一次
            // 这里可以通过记录上次刷新时间来判断
            
            return false;
            
        } catch (Exception e) {
            log.error("【账号{}】检查token状态失败", accountId, e);
            return false;
        }
    }
    
    /**
     * 定时任务：Cookie保活 + _m_h5_tk Token刷新（合并任务）
     *
     * 问题背景：
     * - 原设计有两个独立定时任务：scheduledRefreshMh5tk 和 scheduledCookieKeepAlive
     * - 两个任务都是15-20分钟随机间隔，存在竞争和时序冲突
     * - hasLogin成功后，响应Set-Cookie可能不包含_m_h5_tk
     * - 如果单独刷新_m_h5_tk时Cookie已过期，H5 API不会返回新Token
     *
     * 优化策略：
     * 1. 合并两个任务为单一任务，确保执行顺序
     * 2. 先执行hasLogin保活，确保Cookie有效
     * 3. hasLogin成功后，立即使用最新Cookie刷新_m_h5_tk
     * 4. 如果hasLogin失败，触发浏览器兜底刷新
     * 5. 使用15-20分钟随机间隔，避免固定周期请求
     * 6. 添加随机间隔（5-15秒），避免多账号同时请求被识别为机器人
     */
    @Scheduled(fixedDelay = ONE_MINUTE_MS, initialDelay = ONE_MINUTE_MS)
    public void scheduledCookieKeepAlive() {
        if (System.currentTimeMillis() < nextCookieKeepAliveTime) {
            return;
        }
        scheduleNextCookieKeepAlive();
        try {
            log.info("🔄 开始定期Cookie保活 + Token刷新检查...");

            List<XianyuAccount> accounts = accountMapper.selectList(null);
            int keepAliveSuccessCount = 0;
            int tokenRefreshSuccessCount = 0;
            int failCount = 0;

            for (int index = 0; index < accounts.size(); index++) {
                XianyuAccount account = accounts.get(index);
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                try {
                    if (Integer.valueOf(1).equals(account.getStatus())
                            && riskGuardService.isOperationAllowed(account.getId(), "SESSION_RENEWAL")) {
                        // 第1步：通过hasLogin保持Cookie活跃
                        boolean loginOk = cookieRefreshService.checkLoginStatus(account.getId());
                        
                        if (loginOk) {
                            keepAliveSuccessCount++;
                            log.debug("【账号{}】hasLogin保活成功", account.getId());
                            operationLogService.log(account.getId(),
                                    com.feijimiao.xianyuassistant.constants.OperationConstants.Type.UPDATE,
                                    com.feijimiao.xianyuassistant.constants.OperationConstants.Module.COOKIE,
                                    "hasLogin保活成功",
                                    com.feijimiao.xianyuassistant.constants.OperationConstants.Status.SUCCESS,
                                    com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.COOKIE,
                                    String.valueOf(account.getId()),
                                    null, null, null, null);
                            
                            // 第2步：hasLogin成功后，立即刷新_m_h5_tk（使用最新Cookie）
                            // 关键：必须等hasLogin更新Cookie后，才能获取新Token
                            boolean tokenOk = refreshMh5tkToken(account.getId());
                            if (tokenOk) {
                                tokenRefreshSuccessCount++;
                                log.info("【账号{}】✅ Cookie保活 + Token刷新成功", account.getId());
                            } else {
                                log.warn("【账号{}】⚠️ Cookie保活成功但Token刷新失败", account.getId());
                            }
                        } else {
                            // 第3步兜底：hasLogin失败，触发浏览器刷新Cookie
                            log.warn("【账号{}】hasLogin保活失败，开始触发浏览器兜底刷新Cookie...", account.getId());
                            boolean browserRefreshOk = cookieRefreshService.refreshCookie(account.getId());
                            if (browserRefreshOk) {
                                keepAliveSuccessCount++;
                                // 浏览器刷新成功后，也尝试刷新Token
                                boolean tokenOk = refreshMh5tkToken(account.getId());
                                if (tokenOk) {
                                    tokenRefreshSuccessCount++;
                                }
                                log.info("【账号{}】浏览器兜底刷新Cookie成功", account.getId());
                            } else {
                                failCount++;
                                log.error("【账号{}】hasLogin和浏览器兜底刷新均失败，Cookie已过期，需手动更新", account.getId());
                                triggerCookieExpireNotify(account.getId());
                            }
                        }
                    }
                } catch (Throwable e) {
                    failCount++;
                    log.warn("【账号{}】Cookie保活异常，继续处理其他账号", account.getId(), e);
                }

                if (index < accounts.size() - 1) {
                    try {
                        Thread.sleep(ThreadLocalRandom.current().nextLong(5_000L, 15_001L));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }

            log.info("✅ Cookie保活 + Token刷新完成: 保活成功{}个, Token刷新成功{}个, 失败{}个", 
                    keepAliveSuccessCount, tokenRefreshSuccessCount, failCount);

        } catch (Exception e) {
            log.error("定期Cookie保活检查失败", e);
        }
    }

    /**
     * 定时任务：检查并刷新WebSocket token
     * 与Python完全一致：每分钟检查一次，1小时刷新一次
     *
     * 优化策略：
     * 1. 保持每分钟检查一次（与Python一致）
     * 2. 添加随机间隔（3-8秒），避免多账号同时请求
     */
    @Scheduled(fixedDelay = 60 * 1000, initialDelay = 60 * 1000)
    public void scheduledRefreshWebSocketToken() {
        try {
            // 与Python完全一致：每分钟检查一次，判断是否需要刷新（1小时）
            log.debug("🔄 检查WebSocket token是否需要刷新...");

            List<XianyuAccount> accounts = accountMapper.selectList(null);

            for (int index = 0; index < accounts.size(); index++) {
                XianyuAccount account = accounts.get(index);
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                try {
                    if (Integer.valueOf(1).equals(account.getStatus())
                            && riskGuardService.isOperationAllowed(account.getId(), "TOKEN_RENEW")
                            && needsRefresh(account.getId())) {
                        log.info("🔄 账号{}的WebSocket token即将过期，开始刷新...", account.getId());
                        boolean success = refreshWebSocketToken(account.getId());
                        if (success) {
                            log.info("✅ 账号{}的WebSocket token刷新成功", account.getId());
                        } else {
                            log.warn("⚠️ 账号{}的WebSocket token刷新失败，将在下次检查时重试", account.getId());
                        }
                    }
                } catch (com.feijimiao.xianyuassistant.exception.CaptchaRequiredException e) {
                    log.warn("账号{}刷新 WebSocket Token 需要滑块验证，继续处理其他账号", account.getId());
                } catch (com.feijimiao.xianyuassistant.exception.CookieExpiredException e) {
                    log.warn("账号{} Cookie 已过期，跳过本次 Token 刷新", account.getId());
                } catch (Exception e) {
                    log.warn("账号{}刷新 WebSocket Token 异常，继续处理其他账号", account.getId(), e);
                }

                if (index < accounts.size() - 1) {
                    try {
                        Thread.sleep(ThreadLocalRandom.current().nextLong(3_000L, 8_001L));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }

        } catch (Exception e) {
            log.error("定时检查WebSocket token失败", e);
        }
    }
    
    /**
     * 刷新所有账号的token
     *
     * 优化策略：
     * 1. 添加随机间隔（5-10秒），避免多账号同时请求被识别为机器人
     */
    @Override
    public void refreshAllAccountsTokens() {
        try {
            List<XianyuAccount> accounts = accountMapper.selectList(null);

            int successCount = 0;
            int failCount = 0;

            for (XianyuAccount account : accounts) {
                if (account.getStatus() == 1 && riskGuardService.isOperationAllowed(account.getId(), "TOKEN_RENEW")) { // 只刷新正常且允许续期的账号
                    boolean success = refreshMh5tkToken(account.getId());
                    if (success) {
                        successCount++;
                    } else {
                        failCount++;
                    }

                    // 随机间隔5-10秒，避免频繁请求被检测
                    int randomInterval = 5000 + new java.util.Random().nextInt(5001);
                    Thread.sleep(randomInterval);
                }
            }

            log.info("✅ _m_h5_tk token刷新完成: 成功{}个, 失败{}个", successCount, failCount);

        } catch (Exception e) {
            log.error("刷新所有账号token失败", e);
        }
    }

    private final Map<Long, Long> lastCookieExpireNotifyTimes = new ConcurrentHashMap<>();
    private static final long COOKIE_NOTIFY_INTERVAL_MS = 10 * 60 * 1000L;

    private void triggerCookieExpireNotify(Long accountId) {
        try {
            if (emailNotifyService == null || !emailNotifyService.isCookieExpireNotifyEnabled()) {
                return;
            }
            long now = System.currentTimeMillis();
            Long lastTime = lastCookieExpireNotifyTimes.get(accountId);
            if (lastTime != null && (now - lastTime) < COOKIE_NOTIFY_INTERVAL_MS) {
                log.debug("【账号{}】Cookie过期邮件通知防抖中，跳过", accountId);
                return;
            }
            lastCookieExpireNotifyTimes.put(accountId, now);
            String accountNote = "";
            try {
                XianyuAccount account = accountMapper.selectById(accountId);
                if (account != null) {
                    accountNote = account.getAccountNote() != null ? account.getAccountNote() : "";
                }
            } catch (Exception e) {
                log.debug("获取账号备注失败: {}", e.getMessage());
            }
            emailNotifyService.sendCookieExpireNotifyEmail(accountId, accountNote);
        } catch (Exception e) {
            log.warn("触发Cookie过期邮件通知异常: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 60 * ONE_MINUTE_MS, initialDelay = 5 * ONE_MINUTE_MS)
    public void scheduledCleanPlaywrightTempFiles() {
        try {
            playwrightManager.cleanTempFiles();
        } catch (Exception e) {
            log.warn("清理Playwright临时文件异常: {}", e.getMessage());
        }
    }
}
