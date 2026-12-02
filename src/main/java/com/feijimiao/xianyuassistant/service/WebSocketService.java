package com.feijimiao.xianyuassistant.service;

/**
 * WebSocket服务接口
 */
public interface WebSocketService {

    com.feijimiao.xianyuassistant.enums.WsSendStatus sendMessageAwaitAck(Long accountId, String cid, String toId, String text);

    com.feijimiao.xianyuassistant.enums.WsSendStatus sendImageMessageAwaitAck(Long accountId, String cid, String toId,
                                                                              String imageUrl, int width, int height);

    void completePendingResponse(Long accountId, String mid, int code);

    void forceStopForRiskControl(Long accountId, String reason);

    void startAccountsStaggeredAsync(java.util.List<Long> accountIds);

    /** 在专用启动线程中错峰启动账号，并在每个账号处理后回调进度。 */
    java.util.concurrent.Future<?> startAccountsStaggeredAsync(java.util.List<Long> accountIds,
            java.util.function.Consumer<Long> onAccountProcessed, Runnable onComplete);
    
    /**
     * 启动WebSocket连接
     *
     * @param accountId 账号ID
     * @return 是否成功
     */
    boolean startWebSocket(Long accountId);
    
    /**
     * 使用手动提供的accessToken启动WebSocket连接
     *
     * @param accountId 账号ID
     * @param accessToken 手动提供的accessToken
     * @return 是否成功
     */
    boolean startWebSocketWithToken(Long accountId, String accessToken);
    
    /**
     * 停止WebSocket连接
     *
     * @param accountId 账号ID
     * @return 是否成功
     */
    boolean stopWebSocket(Long accountId);
    
    /**
     * 检查WebSocket连接状态
     *
     * @param accountId 账号ID
     * @return 是否已连接
     */
    boolean isConnected(Long accountId);
    
    /**
     * 停止所有WebSocket连接
     */
    void stopAllWebSockets();

    /** 返回当前已知 WebSocket 客户端的在线状态快照。 */
    java.util.Map<Long, Boolean> getAllConnectionStates();

    /** 建立删除隔离，阻止账号在删除期间被启动或重连。 */
    boolean beginStopping(Long accountId);

    /** 删除流程结束后释放账号删除隔离。 */
    void endStopping(Long accountId);
    
    /**
     * 发送消息
     *
     * @param accountId 账号ID
     * @param cid 会话ID（不带@goofish后缀）
     * @param toId 接收方用户ID（不带@goofish后缀）
     * @param text 消息文本内容
     * @return 是否成功
     */
    boolean sendMessage(Long accountId, String cid, String toId, String text);
    
    /**
     * 发送消息并等待服务端响应结果
     *
     * @param accountId 账号ID
     * @param cid 会话ID
     * @param toId 接收方用户ID
     * @param text 消息文本内容
     * @return true=服务端返回200，false=失败
     */
    boolean sendMessageWithResult(Long accountId, String cid, String toId, String text);
    
    /**
     * 发送图片消息
     *
     * @param accountId 账号ID
     * @param cid 会话ID（不带@goofish后缀）
     * @param toId 接收方用户ID（不带@goofish后缀）
     * @param imageUrl 图片URL
     * @param width 图片宽度
     * @param height 图片高度
     * @return 是否成功
     */
    boolean sendImageMessage(Long accountId, String cid, String toId, String imageUrl, int width, int height);

    /**
     * 发送图片消息并等待服务端响应确认
     */
    boolean sendImageMessageWithResult(Long accountId, String cid, String toId, String imageUrl, int width, int height);
}
