package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.controller.dto.QRLoginResponse;
import com.feijimiao.xianyuassistant.controller.dto.QRStatusResponse;

import java.util.Map;

/**
 * 二维码登录服务接口
 */
public interface QRLoginService {
    
    /**
     * 生成二维码
     */
    QRLoginResponse generateQRCode();

    /** 为指定账号生成更新 Cookie 用的二维码；null 表示新增账号。 */
    QRLoginResponse generateQRCode(Long targetAccountId);
    
    /**
     * 获取会话状态
     */
    QRStatusResponse getSessionStatus(String sessionId);
    
    /**
     * 获取会话Cookie
     */
    Map<String, String> getSessionCookies(String sessionId);
    
    /**
     * 清理过期会话
     */
    void cleanupExpiredSessions();
}
