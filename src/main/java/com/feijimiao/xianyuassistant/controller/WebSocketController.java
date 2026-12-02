package com.feijimiao.xianyuassistant.controller;

import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.controller.dto.BatchWebSocketStatusDTO;
import com.feijimiao.xianyuassistant.controller.dto.StartupStatusDTO;
import com.feijimiao.xianyuassistant.controller.dto.UpdateCookieReqDTO;
import com.feijimiao.xianyuassistant.controller.dto.UpdateCookieRespDTO;
import com.feijimiao.xianyuassistant.service.AccountStartupCoordinator;
import com.feijimiao.xianyuassistant.service.CookieRefreshService;
import com.feijimiao.xianyuassistant.service.WebSocketService;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * WebSocket控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/websocket")
@CrossOrigin(origins = "*")
public class WebSocketController {

    @Autowired
    private WebSocketService webSocketService;

    @Autowired
    private AccountStartupCoordinator accountStartupCoordinator;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper accountMapper;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper batchCookieMapper;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper goodsConfigMapper;

    @Autowired
    @Lazy
    private com.feijimiao.xianyuassistant.service.AccountRiskGuardService riskGuardService;
    
    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.TokenRefreshService tokenRefreshService;
    
    @Autowired
    private CookieRefreshService cookieRefreshService;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.SentMessageSaveService sentMessageSaveService;

    @Autowired
    private com.feijimiao.xianyuassistant.service.AutoReplyDelayService autoReplyDelayService;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.OperationLogService operationLogService;

    @GetMapping("/startupStatus")
    public ResultObject<StartupStatusDTO> getStartupStatus() {
        return ResultObject.success(accountStartupCoordinator.getStartupStatus());
    }

    @PostMapping("/startAll")
    public ResultObject<StartupStatusDTO> startAllEnabledAccounts() {
        try {
            return ResultObject.success(accountStartupCoordinator.triggerStartAllEnabledAccounts(),
                    "已提交账号错峰启动任务");
        } catch (Exception e) {
            log.error("提交全部账号错峰启动失败", e);
            return ResultObject.failed("提交全部账号错峰启动失败");
        }
    }

    @PostMapping("/stopAll")
    public ResultObject<Integer> stopAllAccounts() {
        try {
            return ResultObject.success(accountStartupCoordinator.stopAllAccounts(), "已停止全部在线账号");
        } catch (Exception e) {
            log.error("停止全部账号失败", e);
            return ResultObject.failed("停止全部账号失败");
        }
    }

    /** 批量连接状态只返回安全状态字段，不含 Cookie 或 Token 明文。 */
    @GetMapping("/status/batch")
    public ResultObject<List<BatchWebSocketStatusDTO>> getBatchWebSocketStatus() {
        try {
            List<XianyuAccount> accounts = accountMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<XianyuAccount>()
                            .orderByAsc(XianyuAccount::getId));
            List<BatchWebSocketStatusDTO> items = new ArrayList<>(accounts.size());
            Map<Long, Boolean> connectionStates = webSocketService.getAllConnectionStates();

            for (XianyuAccount account : accounts) {
                BatchWebSocketStatusDTO item = new BatchWebSocketStatusDTO();
                Long accountId = account.getId();
                item.setXianyuAccountId(accountId);
                item.setAccountNote(account.getAccountNote());
                item.setUnb(account.getUnb());
                item.setAccountStatus(account.getStatus());
                item.setAutoConnect(account.getAutoConnect() == null ? 1 : account.getAutoConnect());
                item.setConnected(Boolean.TRUE.equals(connectionStates.get(accountId))
                        || webSocketService.isConnected(accountId));

                com.feijimiao.xianyuassistant.entity.XianyuCookie cookie = batchCookieMapper.selectOne(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.feijimiao.xianyuassistant.entity.XianyuCookie>()
                                .eq(com.feijimiao.xianyuassistant.entity.XianyuCookie::getXianyuAccountId, accountId)
                                .orderByDesc(com.feijimiao.xianyuassistant.entity.XianyuCookie::getCreatedTime)
                                .last("LIMIT 1"));
                item.setCookieStatus(cookie == null ? null : cookie.getCookieStatus());
                item.setHasWebsocketToken(cookie != null && cookie.getWebsocketToken() != null
                        && !cookie.getWebsocketToken().isBlank());
                item.setTokenExpireTime(cookie == null || cookie.getTokenExpireTime() == null
                        ? 0L : cookie.getTokenExpireTime());

                try {
                    Map<String, Object> risk = riskGuardService.getRiskStatus(accountId);
                    Object level = risk.get("riskLevel");
                    Object reason = risk.get("riskReason");
                    item.setRiskLevel(level == null ? "NORMAL" : String.valueOf(level));
                    item.setRiskReason(com.feijimiao.xianyuassistant.utils.SensitiveMaskUtils
                            .maskText(reason == null ? null : String.valueOf(reason)));
                } catch (Exception e) {
                    log.warn("读取账号风控状态失败: accountId={}", accountId, e);
                    item.setRiskLevel("NORMAL");
                    item.setRiskReason(null);
                }

                List<com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig> configs =
                        goodsConfigMapper.selectByAccountId(accountId);
                item.setAutoDeliveryOn(configs != null && configs.stream().anyMatch(config ->
                        config.getXianyuAutoDeliveryOn() != null && config.getXianyuAutoDeliveryOn() == 1));
                item.setAutoReplyOn(configs != null && configs.stream().anyMatch(config ->
                        config.getXianyuAutoReplyOn() != null && config.getXianyuAutoReplyOn() == 1));
                items.add(item);
            }
            return ResultObject.success(items);
        } catch (Exception e) {
            log.error("批量查询WebSocket状态失败", e);
            return ResultObject.failed("批量查询WebSocket状态失败");
        }
    }

    /**
     * 启动WebSocket连接
     */
    @PostMapping("/start")
    public ResultObject<CaptchaInfoDTO> startWebSocket(@RequestBody StartWebSocketReqDTO reqDTO) {
        try {
            log.info("启动WebSocket请求: xianyuAccountId={}, 手动Token={}", 
                    reqDTO.getXianyuAccountId(), 
                    reqDTO.getAccessToken() != null ? "已提供" : "未提供");
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            boolean success;
            if (reqDTO.getAccessToken() != null && !reqDTO.getAccessToken().isEmpty()) {
                // 使用手动提供的 accessToken
                success = webSocketService.startWebSocketWithToken(
                        reqDTO.getXianyuAccountId(), 
                        reqDTO.getAccessToken()
                );
            } else {
                // 自动获取 accessToken
                success = webSocketService.startWebSocket(reqDTO.getXianyuAccountId());
            }
            
            if (success) {
                return ResultObject.success(null, "WebSocket连接已启动");
            } else {
                // 检查具体失败原因
                String errorMessage = getDetailedErrorMessage(reqDTO.getXianyuAccountId());
                return ResultObject.failed(errorMessage);
            }
            
        } catch (com.feijimiao.xianyuassistant.exception.CaptchaRequiredException e) {
            log.warn("⚠️ 需要滑块验证: accountId={}, url={}", reqDTO.getXianyuAccountId(), e.getCaptchaUrl());
            CaptchaInfoDTO captchaInfo = new CaptchaInfoDTO();
            captchaInfo.setNeedCaptcha(true);
            captchaInfo.setCaptchaUrl(e.getCaptchaUrl());
            captchaInfo.setMessage("检测到账号需要完成滑块验证。请完成验证后更新Cookie，点击启动连接会自动更新Token，滑块校验生效会延迟，稍等片刻会自动连接。");
            
            log.info("📋 滑块验证信息:");
            log.info("   - 账号ID: {}", reqDTO.getXianyuAccountId());
            log.info("   - 验证URL: {}", e.getCaptchaUrl());
            log.info("   - 提示: 请访问 https://www.goofish.com/im 完成验证后手动更新Cookie和Token");
            
            ResultObject<CaptchaInfoDTO> result = new ResultObject<>(1001, "需要滑块验证", captchaInfo);
            return result;
        } catch (com.feijimiao.xianyuassistant.exception.CookieNotFoundException e) {
            log.error("Cookie未找到: accountId={}", reqDTO.getXianyuAccountId());
            return ResultObject.failed("WebSocket连接启动失败：" + e.getMessage());
        } catch (com.feijimiao.xianyuassistant.exception.CookieExpiredException e) {
            log.error("Cookie已过期: accountId={}", reqDTO.getXianyuAccountId());
            return ResultObject.failed("WebSocket连接启动失败：" + e.getMessage());
        } catch (com.feijimiao.xianyuassistant.exception.TokenInvalidException e) {
            log.error("Token无效: accountId={}", reqDTO.getXianyuAccountId());
            return ResultObject.failed("WebSocket连接启动失败：" + e.getMessage());
        } catch (Exception e) {
            log.error("启动WebSocket失败", e);
            return ResultObject.failed("启动WebSocket失败: " + e.getMessage());
        }
    }
    
    /**
     * 获取详细的错误信息
     */
    private String getDetailedErrorMessage(Long xianyuAccountId) {
        try {
            // 查询Cookie信息
            com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper cookieMapper = 
                    applicationContext.getBean(com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper.class);
            
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.feijimiao.xianyuassistant.entity.XianyuCookie> cookieQuery = 
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
            cookieQuery.eq(com.feijimiao.xianyuassistant.entity.XianyuCookie::getXianyuAccountId, xianyuAccountId)
                    .orderByDesc(com.feijimiao.xianyuassistant.entity.XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            com.feijimiao.xianyuassistant.entity.XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);
            
            if (cookie == null) {
                return "WebSocket连接启动失败：未找到账号Cookie，请先配置Cookie";
            }
            
            // 检查Cookie状态
            if (cookie.getCookieStatus() != null && cookie.getCookieStatus() == 2) {
                return "WebSocket连接启动失败：Cookie已过期，请更新Cookie后重试";
            }
            
            if (cookie.getCookieStatus() != null && cookie.getCookieStatus() == 3) {
                return "WebSocket连接启动失败：Cookie已失效，请重新获取Cookie";
            }
            
            // 检查Cookie文本是否为空
            if (cookie.getCookieText() == null || cookie.getCookieText().trim().isEmpty()) {
                return "WebSocket连接启动失败：Cookie内容为空，请重新配置Cookie";
            }
            
            // 检查WebSocket Token
            if (cookie.getWebsocketToken() != null && !cookie.getWebsocketToken().isEmpty()) {
                // 检查Token是否过期
                if (cookie.getTokenExpireTime() != null) {
                    long now = System.currentTimeMillis();
                    if (cookie.getTokenExpireTime() <= now) {
                        return "WebSocket连接启动失败：WebSocket Token已过期，系统将自动刷新Token，请稍后重试";
                    }
                }
                // Token存在且未过期，但连接失败
                return "WebSocket连接启动失败：WebSocket Token无效或连接被拒绝，请尝试更新Cookie或稍后重试";
            }
            
            // Token不存在，可能是获取Token失败
            return "WebSocket连接启动失败：无法获取WebSocket Token，请检查Cookie是否有效或稍后重试";
            
        } catch (Exception e) {
            log.error("获取详细错误信息失败", e);
            return "WebSocket连接启动失败：系统错误，请查看日志获取详细信息";
        }
    }

    /**
     * 停止WebSocket连接
     */
    @PostMapping("/stop")
    public ResultObject<String> stopWebSocket(@RequestBody StopWebSocketReqDTO reqDTO) {
        try {
            log.info("停止WebSocket请求: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            boolean success = webSocketService.stopWebSocket(reqDTO.getXianyuAccountId());
            
            if (success) {
                return ResultObject.success("WebSocket连接已停止");
            } else {
                return ResultObject.failed("WebSocket连接停止失败");
            }
            
        } catch (Exception e) {
            log.error("停止WebSocket失败", e);
            return ResultObject.failed("停止WebSocket失败: " + e.getMessage());
        }
    }

    /**
     * 发送消息
     */
    @PostMapping("/sendMessage")
    public ResultObject<String> sendMessage(@RequestBody SendMessageReqDTO reqDTO) {
        try {
            log.info("发送消息请求: xianyuAccountId={}, cid={}, toId={}, textLength={}",
                    reqDTO.getXianyuAccountId(), reqDTO.getCid(), reqDTO.getToId(),
                    reqDTO.getText() == null ? 0 : reqDTO.getText().length());
            
            // 参数校验
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            if (reqDTO.getCid() == null || reqDTO.getCid().isEmpty()) {
                return ResultObject.failed("会话ID(cid)不能为空");
            }
            if (reqDTO.getToId() == null || reqDTO.getToId().isEmpty()) {
                return ResultObject.failed("接收方ID(toId)不能为空");
            }
            if (reqDTO.getText() == null || reqDTO.getText().isEmpty()) {
                return ResultObject.failed("消息内容不能为空");
            }
            
            // 检查WebSocket连接状态
            if (!webSocketService.isConnected(reqDTO.getXianyuAccountId())) {
                return ResultObject.failed("WebSocket未连接，请先启动连接");
            }
            
            // 发送消息
            boolean success = webSocketService.sendMessage(
                    reqDTO.getXianyuAccountId(),
                    reqDTO.getCid(),
                    reqDTO.getToId(),
                    reqDTO.getText()
            );
            
            if (success) {
                sentMessageSaveService.saveManualReply(
                        reqDTO.getXianyuAccountId(),
                        reqDTO.getCid(),
                        reqDTO.getToId(),
                        reqDTO.getText(),
                        reqDTO.getXyGoodsId()
                );
                String sId = reqDTO.getToId() + "@goofish";
                autoReplyDelayService.recordSellerManualReply(
                        reqDTO.getXianyuAccountId(),
                        reqDTO.getXyGoodsId(),
                        sId
                );
                return ResultObject.success("消息发送成功");
            } else {
                return ResultObject.failed("消息发送失败");
            }
            
        } catch (Exception e) {
            log.error("发送消息失败", e);
            return ResultObject.failed("发送消息失败: " + e.getMessage());
        }
    }
    
    /**
     * 发送图片消息
     */
    @PostMapping("/sendImageMessage")
    public ResultObject<String> sendImageMessage(@RequestBody SendImageMessageReqDTO reqDTO) {
        try {
            log.info("发送图片消息请求: xianyuAccountId={}, cid={}, toId={}",
                    reqDTO.getXianyuAccountId(), reqDTO.getCid(), reqDTO.getToId());
            
            // 参数校验
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            if (reqDTO.getCid() == null || reqDTO.getCid().isEmpty()) {
                return ResultObject.failed("会话ID(cid)不能为空");
            }
            if (reqDTO.getToId() == null || reqDTO.getToId().isEmpty()) {
                return ResultObject.failed("接收方ID(toId)不能为空");
            }
            if (reqDTO.getImageUrl() == null || reqDTO.getImageUrl().isEmpty()) {
                return ResultObject.failed("图片URL不能为空");
            }
            
            // 检查WebSocket连接状态
            if (!webSocketService.isConnected(reqDTO.getXianyuAccountId())) {
                return ResultObject.failed("WebSocket未连接，请先启动连接");
            }
            
            // 获取图片尺寸，默认800x600
            int width = reqDTO.getWidth() != null && reqDTO.getWidth() > 0 ? reqDTO.getWidth() : 800;
            int height = reqDTO.getHeight() != null && reqDTO.getHeight() > 0 ? reqDTO.getHeight() : 600;
            
            // 发送图片消息
            boolean success = webSocketService.sendImageMessage(
                    reqDTO.getXianyuAccountId(),
                    reqDTO.getCid(),
                    reqDTO.getToId(),
                    reqDTO.getImageUrl(),
                    width,
                    height
            );
            
            if (success) {
                sentMessageSaveService.saveManualImageReply(
                        reqDTO.getXianyuAccountId(),
                        reqDTO.getCid(),
                        reqDTO.getToId(),
                        reqDTO.getImageUrl(),
                        reqDTO.getXyGoodsId()
                );
                String sId = reqDTO.getToId() + "@goofish";
                autoReplyDelayService.recordSellerManualReply(
                        reqDTO.getXianyuAccountId(),
                        reqDTO.getXyGoodsId(),
                        sId
                );
                return ResultObject.success("图片消息发送成功");
            } else {
                return ResultObject.failed("图片消息发送失败");
            }
            
        } catch (Exception e) {
            log.error("发送图片消息失败", e);
            return ResultObject.failed("发送图片消息失败: " + e.getMessage());
        }
    }

    /**
     * 检查WebSocket连接状态
     */
    @PostMapping("/status")
    public ResultObject<WebSocketStatusRespDTO> getWebSocketStatus(@RequestBody GetWebSocketStatusReqDTO reqDTO) {
        try {
            // 优化：将日志级别从INFO降为DEBUG，减少日志刷屏
            log.debug("查询WebSocket状态: xianyuAccountId={}", reqDTO.getXianyuAccountId());

            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }

            boolean connected = webSocketService.isConnected(reqDTO.getXianyuAccountId());

            WebSocketStatusRespDTO respDTO = new WebSocketStatusRespDTO();
            respDTO.setXianyuAccountId(reqDTO.getXianyuAccountId());
            respDTO.setConnected(connected);
            respDTO.setStatus(connected ? "已连接" : "未连接");

            // 获取Cookie状态和Cookie值
            com.feijimiao.xianyuassistant.service.AccountService accountService =
                    applicationContext.getBean(com.feijimiao.xianyuassistant.service.AccountService.class);

            // 查询Cookie信息
            com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper cookieMapper =
                    applicationContext.getBean(com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper.class);

            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.feijimiao.xianyuassistant.entity.XianyuCookie> cookieQuery =
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
            cookieQuery.eq(com.feijimiao.xianyuassistant.entity.XianyuCookie::getXianyuAccountId, reqDTO.getXianyuAccountId())
                    .orderByDesc(com.feijimiao.xianyuassistant.entity.XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            com.feijimiao.xianyuassistant.entity.XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie != null) {
                respDTO.setCookieStatus(cookie.getCookieStatus());
                respDTO.setCookieText(cookie.getCookieText());
                respDTO.setMH5Tk(cookie.getMH5Tk());
                respDTO.setWebsocketToken(cookie.getWebsocketToken());
                respDTO.setTokenExpireTime(cookie.getTokenExpireTime());

                // 构建简洁的状态信息
                StringBuilder statusInfo = new StringBuilder();
                statusInfo.append("账号ID=").append(reqDTO.getXianyuAccountId());
                statusInfo.append(", 连接=").append(connected ? "✅" : "❌");
                statusInfo.append(", Cookie=").append(getCookieStatusText(cookie.getCookieStatus()));
                statusInfo.append(", Token=").append(cookie.getWebsocketToken() != null ? "✅" : "❌");

                if (cookie.getTokenExpireTime() != null) {
                    long now = System.currentTimeMillis();
                    long remaining = cookie.getTokenExpireTime() - now;
                    if (remaining > 0) {
                        statusInfo.append(", 剩余").append(remaining / 1000).append("秒");
                    } else {
                        statusInfo.append(", Token已过期");
                    }
                }

                // 优化：将日志级别从INFO降为DEBUG，减少日志刷屏
                log.debug("✅ WebSocket状态: {}", statusInfo);
            } else {
                respDTO.setCookieStatus(null);
                respDTO.setCookieText(null);
                respDTO.setWebsocketToken(null);
                respDTO.setTokenExpireTime(null);

                log.warn("⚠️ WebSocket状态: 账号ID={}, 连接={}, Cookie=未找到",
                        reqDTO.getXianyuAccountId(), connected ? "✅" : "❌");
            }

            com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper goodsConfigMapper =
                    applicationContext.getBean(com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper.class);
            try {
                java.util.List<com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig> configs =
                        goodsConfigMapper.selectByAccountId(reqDTO.getXianyuAccountId());
                boolean hasAutoDelivery = configs != null && configs.stream()
                        .anyMatch(c -> c.getXianyuAutoDeliveryOn() != null && c.getXianyuAutoDeliveryOn() == 1);
                boolean hasAutoReply = configs != null && configs.stream()
                        .anyMatch(c -> c.getXianyuAutoReplyOn() != null && c.getXianyuAutoReplyOn() == 1);
                respDTO.setAutoDeliveryOn(hasAutoDelivery);
                respDTO.setAutoReplyOn(hasAutoReply);
            } catch (Exception e) {
                respDTO.setAutoDeliveryOn(null);
                respDTO.setAutoReplyOn(null);
            }

            return ResultObject.success(respDTO);

        } catch (Exception e) {
            log.error("查询WebSocket状态失败", e);
            return ResultObject.failed("查询WebSocket状态失败: " + e.getMessage());
        }
    }
    
    /**
     * 获取Cookie状态文本描述
     */
    private String getCookieStatusText(Integer cookieStatus) {
        if (cookieStatus == null) {
            return "未知";
        }
        switch (cookieStatus) {
            case 1:
                return "✅ 有效";
            case 2:
                return "⚠️ 已过期";
            case 3:
                return "❌ 已失效";
            default:
                return "未知状态(" + cookieStatus + ")";
        }
    }
    
    /**
     * 清除验证等待状态
     */
    @PostMapping("/clearCaptchaWait")
    public ResultObject<String> clearCaptchaWait(@RequestBody ClearCaptchaWaitReqDTO reqDTO) {
        try {
            log.info("清除验证等待状态: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            // 调用tokenService清除等待状态
            com.feijimiao.xianyuassistant.service.WebSocketTokenService tokenService = 
                    applicationContext.getBean(com.feijimiao.xianyuassistant.service.WebSocketTokenService.class);
            tokenService.clearCaptchaWait(reqDTO.getXianyuAccountId());
            
            return ResultObject.success("验证等待状态已清除，可以重新请求");
            
        } catch (Exception e) {
            log.error("清除验证等待状态失败", e);
            return ResultObject.failed("清除验证等待状态失败: " + e.getMessage());
        }
    }

    /**
     * 更新Cookie
     */
    @PostMapping("/updateCookie")
    public ResultObject<UpdateCookieRespDTO> updateCookie(@RequestBody UpdateCookieReqDTO reqDTO) {
        try {
            log.info("更新Cookie请求: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            if (reqDTO.getCookieText() == null || reqDTO.getCookieText().trim().isEmpty()) {
                return ResultObject.failed("Cookie不能为空");
            }
            
            // 检查账号是否存在
            com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper accountMapper = 
                    applicationContext.getBean(com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper.class);
            XianyuAccount account = accountMapper.selectById(reqDTO.getXianyuAccountId());
            if (account == null) {
                return ResultObject.failed("账号不存在");
            }
            
            // 从Cookie中提取UNB
            String unb = extractUnbFromCookie(reqDTO.getCookieText());
            if (unb == null || unb.isEmpty()) {
                return ResultObject.failed("无法从Cookie中提取UNB信息，请确保Cookie包含unb字段");
            }
            
            // 更新Cookie
            com.feijimiao.xianyuassistant.service.AccountService accountService = 
                    applicationContext.getBean(com.feijimiao.xianyuassistant.service.AccountService.class);
            accountService.updateAccountCookie(reqDTO.getXianyuAccountId(), unb, reqDTO.getCookieText());
            
            // 记录操作日志
            operationLogService.log(reqDTO.getXianyuAccountId(),
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Type.UPDATE,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Module.COOKIE,
                    "Cookie手动更新成功",
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Status.SUCCESS,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.COOKIE,
                    String.valueOf(reqDTO.getXianyuAccountId()),
                    null, null, null, null);
            
            UpdateCookieRespDTO respDTO = new UpdateCookieRespDTO();
            respDTO.setMessage("Cookie更新成功");
            return ResultObject.success(respDTO);
        } catch (Exception e) {
            log.error("更新Cookie失败", e);
            
            // 记录失败日志
            operationLogService.log(reqDTO.getXianyuAccountId(),
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Type.UPDATE,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Module.COOKIE,
                    "Cookie手动更新失败",
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Status.FAIL,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.COOKIE,
                    String.valueOf(reqDTO.getXianyuAccountId()),
                    null, null, e.getMessage(), null);
            
            return ResultObject.failed("更新Cookie失败: " + e.getMessage());
        }
    }
    
    /**
     * 从Cookie字符串中提取UNB值
     *
     * @param cookie Cookie字符串
     * @return UNB值，如果未找到则返回null
     */
    /**
     * 手动刷新Token
     */
    @PostMapping("/refreshToken")
    public ResultObject<RefreshTokenRespDTO> refreshToken(@RequestBody RefreshTokenReqDTO reqDTO) {
        try {
            log.info("手动刷新Token请求: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            RefreshTokenRespDTO respDTO = new RefreshTokenRespDTO();
            
            // 刷新_m_h5_tk token
            log.info("【账号{}】开始刷新_m_h5_tk token...", reqDTO.getXianyuAccountId());
            boolean mh5tkSuccess = tokenRefreshService.refreshMh5tkToken(reqDTO.getXianyuAccountId());
            respDTO.setMh5tkRefreshed(mh5tkSuccess);
            
            // 刷新WebSocket token
            log.info("【账号{}】开始刷新WebSocket token...", reqDTO.getXianyuAccountId());
            boolean wsTokenSuccess = tokenRefreshService.refreshWebSocketToken(reqDTO.getXianyuAccountId());
            respDTO.setWsTokenRefreshed(wsTokenSuccess);
            
            if (mh5tkSuccess && wsTokenSuccess) {
                respDTO.setMessage("✅ 所有Token刷新成功");
                log.info("【账号{}】✅ 所有Token刷新成功", reqDTO.getXianyuAccountId());
                
                operationLogService.log(reqDTO.getXianyuAccountId(),
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                        "Token手动刷新成功",
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Status.SUCCESS,
                        com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                        String.valueOf(reqDTO.getXianyuAccountId()),
                        null, null, null, null);
                
                return ResultObject.success(respDTO);
            } else if (mh5tkSuccess || wsTokenSuccess) {
                respDTO.setMessage("⚠️ 部分Token刷新成功");
                log.warn("【账号{}】⚠️ 部分Token刷新成功", reqDTO.getXianyuAccountId());
                
                operationLogService.log(reqDTO.getXianyuAccountId(),
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                        "Token部分刷新成功",
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Status.PARTIAL,
                        com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                        String.valueOf(reqDTO.getXianyuAccountId()),
                        null, null, "_m_h5_tk=" + mh5tkSuccess + ", ws=" + wsTokenSuccess, null);
                
                return ResultObject.success(respDTO);
            } else {
                respDTO.setMessage("❌ Token刷新失败，请检查Cookie是否有效");
                log.error("【账号{}】❌ Token刷新失败", reqDTO.getXianyuAccountId());
                
                operationLogService.log(reqDTO.getXianyuAccountId(),
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                        "Token手动刷新失败",
                        com.feijimiao.xianyuassistant.constants.OperationConstants.Status.FAIL,
                        com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                        String.valueOf(reqDTO.getXianyuAccountId()),
                        null, null, "Cookie可能无效", null);
                
                return ResultObject.failed("Token刷新失败，请检查Cookie是否有效");
            }
            
        } catch (Exception e) {
            log.error("手动刷新Token异常: xianyuAccountId={}", reqDTO.getXianyuAccountId(), e);
            
            operationLogService.log(reqDTO.getXianyuAccountId(),
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Type.REFRESH,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                    "Token手动刷新异常",
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Status.FAIL,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                    String.valueOf(reqDTO.getXianyuAccountId()),
                    null, null, e.getMessage(), null);
            
            return ResultObject.failed("刷新Token异常: " + e.getMessage());
        }
    }
    
    /**
     * 手动更新WebSocket Token
     */
    @PostMapping("/updateToken")
    public ResultObject<String> updateToken(@RequestBody UpdateTokenReqDTO reqDTO) {
        try {
            log.info("手动更新Token请求: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            if (reqDTO.getWebsocketToken() == null || reqDTO.getWebsocketToken().trim().isEmpty()) {
                return ResultObject.failed("WebSocket Token不能为空");
            }
            
            // 获取WebSocketTokenService
            com.feijimiao.xianyuassistant.service.WebSocketTokenService tokenService = 
                    applicationContext.getBean(com.feijimiao.xianyuassistant.service.WebSocketTokenService.class);
            
            // 保存Token
            tokenService.saveToken(reqDTO.getXianyuAccountId(), reqDTO.getWebsocketToken().trim());
            
            log.info("【账号{}】✅ WebSocket Token手动更新成功", reqDTO.getXianyuAccountId());
            
            operationLogService.log(reqDTO.getXianyuAccountId(),
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Type.UPDATE,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                    "WebSocket Token手动更新成功",
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Status.SUCCESS,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                    String.valueOf(reqDTO.getXianyuAccountId()),
                    null, null, null, null);
            
            return ResultObject.success("Token更新成功");
            
        } catch (Exception e) {
            log.error("手动更新Token异常: xianyuAccountId={}", reqDTO.getXianyuAccountId(), e);
            
            operationLogService.log(reqDTO.getXianyuAccountId(),
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Type.UPDATE,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Module.TOKEN,
                    "WebSocket Token手动更新失败",
                    com.feijimiao.xianyuassistant.constants.OperationConstants.Status.FAIL,
                    com.feijimiao.xianyuassistant.constants.OperationConstants.TargetType.TOKEN,
                    String.valueOf(reqDTO.getXianyuAccountId()),
                    null, null, e.getMessage(), null);
            
            return ResultObject.failed("更新Token异常: " + e.getMessage());
        }
    }
    
    /**
     * 刷新Cookie
     * 参考Python: 通过hasLogin接口刷新Cookie
     */
    @PostMapping("/refreshCookie")
    public ResultObject<String> refreshCookie(@RequestBody RefreshCookieReqDTO reqDTO) {
        try {
            log.info("手动刷新Cookie请求: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            // 调用Cookie刷新服务
            boolean success = cookieRefreshService.refreshCookie(reqDTO.getXianyuAccountId());
            
            if (success) {
                log.info("【账号{}】✅ Cookie刷新成功", reqDTO.getXianyuAccountId());
                return ResultObject.success("Cookie刷新成功");
            } else {
                log.error("【账号{}】❌ Cookie刷新失败，请手动更新Cookie", reqDTO.getXianyuAccountId());
                return ResultObject.failed("Cookie刷新失败，请手动更新Cookie");
            }
            
        } catch (Exception e) {
            log.error("手动刷新Cookie异常: xianyuAccountId={}", reqDTO.getXianyuAccountId(), e);
            return ResultObject.failed("刷新Cookie异常: " + e.getMessage());
        }
    }
    
    /**
     * 检查登录状态
     */
    @PostMapping("/checkLogin")
    public ResultObject<String> checkLogin(@RequestBody CheckLoginReqDTO reqDTO) {
        try {
            log.info("检查登录状态请求: xianyuAccountId={}", reqDTO.getXianyuAccountId());
            
            if (reqDTO.getXianyuAccountId() == null) {
                return ResultObject.failed("账号ID不能为空");
            }
            
            // 调用Cookie刷新服务检查登录状态
            boolean valid = cookieRefreshService.checkLoginStatus(reqDTO.getXianyuAccountId());
            
            if (valid) {
                log.info("【账号{}】✅ 登录状态有效", reqDTO.getXianyuAccountId());
                return ResultObject.success("登录状态有效");
            } else {
                log.warn("【账号{}】⚠️ 登录状态无效，请更新Cookie", reqDTO.getXianyuAccountId());
                return ResultObject.failed("登录状态无效，请更新Cookie");
            }
            
        } catch (Exception e) {
            log.error("检查登录状态异常: xianyuAccountId={}", reqDTO.getXianyuAccountId(), e);
            return ResultObject.failed("检查登录状态异常: " + e.getMessage());
        }
    }

    private String extractUnbFromCookie(String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return null;
        }
        
        // 查找unb=后面的值
        String[] cookieParts = cookie.split(";\\s*");
        for (String part : cookieParts) {
            if (part.startsWith("unb=")) {
                return part.substring(4); // "unb=".length() = 4
            }
        }
        
        return null;
    }

    /**
     * 启动WebSocket连接请求DTO
     */
    @Data
    public static class StartWebSocketReqDTO {
        private Long xianyuAccountId;  // 账号ID
        private String accessToken;    // 可选：手动提供的accessToken
    }

    /**
     * 停止WebSocket连接请求DTO
     */
    @Data
    public static class StopWebSocketReqDTO {
        private Long xianyuAccountId;  // 账号ID
    }

    /**
     * 获取WebSocket状态请求DTO
     */
    @Data
    public static class GetWebSocketStatusReqDTO {
        private Long xianyuAccountId;  // 账号ID
    }

    /**
     * 清除验证等待状态请求DTO
     */
    @Data
    public static class ClearCaptchaWaitReqDTO {
        private Long xianyuAccountId;  // 账号ID
    }
    
    /**
     * 手动刷新Token请求DTO
     */
    @Data
    public static class RefreshTokenReqDTO {
        private Long xianyuAccountId;  // 账号ID
    }
    
    /**
     * 手动更新Token请求DTO
     */
    @Data
    public static class UpdateTokenReqDTO {
        private Long xianyuAccountId;    // 账号ID
        private String websocketToken;   // WebSocket Token
    }
    
    /**
     * 手动刷新Token响应DTO
     */
    @Data
    public static class RefreshTokenRespDTO {
        private Boolean mh5tkRefreshed;   // _m_h5_tk是否刷新成功
        private Boolean wsTokenRefreshed; // websocket_token是否刷新成功
        private String message;           // 提示信息
    }

    /**
     * WebSocket状态响应DTO
     */
    @Data
    public static class WebSocketStatusRespDTO {
        private Long xianyuAccountId;  // 账号ID
        private Boolean connected;     // 是否已连接
        private String status;         // 连接状态描述
        private Integer cookieStatus;  // Cookie状态 1:有效 2:过期 3:失效
        private String cookieText;     // Cookie值
        private String mH5Tk;          // H5 Token (_m_h5_tk)
        private String websocketToken; // WebSocket Token
        private Long tokenExpireTime;  // Token过期时间戳（毫秒）
        private Boolean autoDeliveryOn; // 是否有商品开启了自动发货
        private Boolean autoReplyOn;     // 是否有商品开启了自动回复
    }
    
    /**
     * 滑块验证信息响应DTO
     */
    @Data
    public static class CaptchaInfoDTO {
        private Boolean needCaptcha;  // 是否需要验证
        private String captchaUrl;    // 验证链接
        private String message;       // 提示信息
    }
    
    /**
     * 发送消息请求DTO
     */
    @Data
    public static class SendMessageReqDTO {
        private Long xianyuAccountId;  // 账号ID
        private String cid;            // 会话ID（不带@goofish后缀）
        private String toId;           // 接收方用户ID（不带@goofish后缀）
        private String text;           // 消息文本内容
        private String xyGoodsId;      // 闲鱼商品ID
    }
    
    /**
     * 发送图片消息请求DTO
     */
    @Data
    public static class SendImageMessageReqDTO {
        private Long xianyuAccountId;  // 账号ID
        private String cid;            // 会话ID（不带@goofish后缀）
        private String toId;           // 接收方用户ID（不带@goofish后缀）
        private String imageUrl;       // 图片URL
        private Integer width;         // 图片宽度（可选，默认800）
        private Integer height;        // 图片高度（可选，默认600）
        private String xyGoodsId;      // 闲鱼商品ID（可选）
    }
    
    /**
     * 刷新Cookie请求DTO
     */
    @Data
    public static class RefreshCookieReqDTO {
        private Long xianyuAccountId;  // 账号ID
    }
    
    /**
     * 检查登录状态请求DTO
     */
    @Data
    public static class CheckLoginReqDTO {
        private Long xianyuAccountId;  // 账号ID
    }
}
