package com.feijimiao.xianyuassistant.websocket.handler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.feijimiao.xianyuassistant.config.WebSocketConfig;
import com.feijimiao.xianyuassistant.entity.XianyuChatMessage;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageData;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageReceivedEvent;
import com.feijimiao.xianyuassistant.service.GoodsInfoService;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo;
import com.feijimiao.xianyuassistant.utils.MessageDecryptUtils;
import org.springframework.beans.BeanUtils;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 同步包消息处理器
 * 处理 /s/para 和 /s/sync 类型的聊天消息
 * 
 * <p>职责：</p>
 * <ul>
 *   <li>解密同步包中的加密消息</li>
 *   <li>解析消息字段，构建 XianyuChatMessage 对象</li>
 *   <li>发布 ChatMessageReceivedEvent 事件</li>
 * </ul>
 */
@Slf4j
@Component
public class SyncMessageHandler extends AbstractLwpHandler {
    
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    
    @Autowired
    private GoodsInfoService goodsInfoService;
    
    @Autowired
    private WebSocketConfig webSocketConfig;
    
    private final ObjectMapper objectMapper = new ObjectMapper();
    
    @Override
    public String getLwpPath() {
        return "/s/para"; // 也支持 /s/sync
    }
    
    @Override
    protected Object parseParams(String accountId, Map<String, Object> messageData) {
        try {
            SyncMessageParams params = new SyncMessageParams();
            
            // 获取body
            Map<String, Object> body = getMap(messageData, "body");
            if (body == null) {
                return null;
            }
            
            // 获取syncPushPackage
            Map<String, Object> syncPushPackage = getMap(body, "syncPushPackage");
            if (syncPushPackage == null) {
                return null;
            }
            
            // 获取data列表
            List<Object> dataList = getList(syncPushPackage, "data");
            if (dataList == null || dataList.isEmpty()) {
                return null;
            }
            
            params.setDataList(dataList);
            params.setMessageCount(dataList.size());
            
            return params;
            
        } catch (Exception e) {
            log.error("【账号{}】解析同步包参数失败", accountId, e);
            return null;
        }
    }
    
    @Override
    protected Object doHandle(String accountId, Object params, Map<String, Object> messageData) {
        SyncMessageParams syncParams = (SyncMessageParams) params;
        List<String> decryptedMessages = new ArrayList<>();
        
        // 获取lwp字段
        String lwp = getString(messageData, "lwp");
        
        log.info("【账号{}】收到闲鱼原始消息: lwp={}, messageCount={}", accountId, lwp, syncParams.getMessageCount());
        
        // 处理每条加密消息
        for (int i = 0; i < syncParams.getDataList().size(); i++) {
            Object item = syncParams.getDataList().get(i);
            if (!(item instanceof Map)) {
                continue;
            }
            
            @SuppressWarnings("unchecked")
            Map<String, Object> syncData = (Map<String, Object>) item;
            
            String encryptedData = getString(syncData, "data");
            if (encryptedData == null) {
                continue;
            }
            
            log.info("【账号{}】加密消息[{}]: {}", accountId, i, encryptedData);
            
            // 解密消息
            String decryptedData = MessageDecryptUtils.decrypt(encryptedData);
            if (decryptedData != null) {
                log.info("【账号{}】解密消息[{}]: {}", accountId, i, decryptedData);
                decryptedMessages.add(decryptedData);
                
                // 打印解密后的原始消息（根据配置开关）
                if (webSocketConfig.isPrintRawMessage()) {
                    log.info("【账号{}】📝 解密后的原始消息[{}]:\n{}", 
                            accountId, i, formatJson(decryptedData));
                }
                
                // 解析并发布事件
                parseAndPublishEvent(accountId, decryptedData, lwp);
            } else {
                log.warn("【账号{}】消息解密失败[{}]", accountId, i);
            }
        }
        
        return decryptedMessages;
    }
    
    @Override
    protected void postHandle(String accountId, Object result, Map<String, Object> messageData) {
        // 处理完成，不需要额外日志
    }
    
    /**
     * 解析消息并发布事件
     * 
     * @param accountId 账号ID
     * @param decryptedData 解密后的JSON数据
     * @param lwp WebSocket消息路径
     */
    private void parseAndPublishEvent(String accountId, String decryptedData, String lwp) {
        try {
            // 解析JSON
            @SuppressWarnings("unchecked")
            Map<String, Object> data = objectMapper.readValue(decryptedData, Map.class);
            
            // 检查消息类型
            Object typeObj = data.get("2");
            if (typeObj != null && "2".equals(typeObj.toString())) {
                // 已读回执，不处理
                return;
            }
            
            // 检查是否是聊天消息
            Object field1 = data.get("1");
            if (!(field1 instanceof Map)) {
                return;
            }
            
            @SuppressWarnings("unchecked")
            Map<String, Object> messageInfo = (Map<String, Object>) field1;
            
            // 创建消息实体
            XianyuChatMessage message = new XianyuChatMessage();
            Long accountIdLong = Long.parseLong(accountId);
            message.setXianyuAccountId(accountIdLong);
            message.setLwp(lwp);
            
            // 提取pnm_id（字段1.3）
            String pnmId = extractString(messageInfo, "3");
            if (pnmId == null || pnmId.isEmpty()) {
                return;
            }
            message.setPnmId(pnmId);
            
            // 提取s_id（字段1.2）
            message.setSId(extractString(messageInfo, "2"));
            
            // 提取时间戳（字段1.5）
            message.setMessageTime(extractLong(messageInfo, "5"));
            
            // 提取字段1.6的内容
            Object field6 = messageInfo.get("6");
            if (field6 instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> field6Map = (Map<String, Object>) field6;
                
                // 提取字段1.6.3
                Object field63 = field6Map.get("3");
                if (field63 instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> field63Map = (Map<String, Object>) field63;
                    
                    // 提取字段1.6.3.5中的contentType
                    String field635 = extractString(field63Map, "5");
                    if (field635 != null) {
                        try {
                            // 解析JSON字符串获取contentType
                            @SuppressWarnings("unchecked")
                            Map<String, Object> contentMap = objectMapper.readValue(field635, Map.class);
                            Integer contentType = extractInteger(contentMap, "contentType");
                            message.setContentType(contentType);
                            
                            log.info("【账号{}】提取contentType: contentType={}, field635={}", 
                                    accountId, contentType, field635.length() > 200 ? field635.substring(0, 200) + "..." : field635);
                        } catch (Exception e) {
                            log.warn("【账号{}】解析contentType失败: field635={}, error={}", 
                                    accountId, field635.length() > 100 ? field635.substring(0, 100) + "..." : field635, e.getMessage());
                        }
                    } else {
                        log.debug("【账号{}】字段1.6.3.5为空，无法提取contentType", accountId);
                    }
                } else {
                    log.debug("【账号{}】字段1.6.3不存在或不是Map类型", accountId);
                }
            } else {
                log.debug("【账号{}】字段1.6不存在或不是Map类型", accountId);
            }
            
            // 提取字段1.10的内容
            Object field10 = messageInfo.get("10");
            if (field10 instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> field10Map = (Map<String, Object>) field10;
                
                // 提取各个字段
                message.setMsgContent(extractString(field10Map, "reminderContent"));
                String reminderTitle = extractString(field10Map, "reminderTitle");
                String reminderContent = extractString(field10Map, "reminderContent");
                String senderUserName = reminderTitle;
                if (reminderContent != null && !reminderContent.isEmpty()) {
                    int nameEnd = reminderContent.indexOf(" 向你发送了一条新消息");
                    if (nameEnd > 0) {
                        senderUserName = reminderContent.substring(0, nameEnd);
                    } else {
                        nameEnd = reminderContent.indexOf(" ：");
                        if (nameEnd > 0 && nameEnd < 20) {
                            senderUserName = reminderContent.substring(0, nameEnd);
                        }
                    }
                }
                message.setSenderUserName(senderUserName);
                message.setSenderUserId(extractString(field10Map, "senderUserId"));
                
                // 提取reminderUrl并解析商品ID
                String reminderUrl = extractString(field10Map, "reminderUrl");
                message.setReminderUrl(reminderUrl);
                if (reminderUrl != null) {
                    String goodsId = extractItemIdFromUrl(reminderUrl);
                    message.setXyGoodsId(goodsId);
                }
                
                message.setSenderAppV(extractString(field10Map, "_appVersion"));
                message.setSenderOsType(extractString(field10Map, "_platform"));
            }
            
            // 保存完整消息体
            message.setCompleteMsg(decryptedData);
            
            // 发布消息接收事件
            publishChatMessageReceivedEvent(message);
            
        } catch (Exception e) {
            log.error("【账号{}】解析消息异常: lwp={}, error={}", accountId, lwp, e.getMessage(), e);
        }
    }
    
    /**
     * 发布聊天消息接收事件
     */
    private void publishChatMessageReceivedEvent(XianyuChatMessage message) {
        try {
            // 转换为 ChatMessageData
            ChatMessageData messageData = new ChatMessageData();
            BeanUtils.copyProperties(message, messageData);
            
            // 从完整消息中提取订单ID、卡片标题、系统标记与买卖角色
            populateTradeSignals(messageData, message.getCompleteMsg());
            String orderId = messageData.getOrderId();
            
            log.info("【账号{}】准备发布ChatMessageReceivedEvent事件，完整消息对象: \n" +
                    "  pnmId={}\n" +
                    "  sId={}\n" +
                    "  lwp={}\n" +
                    "  contentType={}\n" +
                    "  msgContent={}\n" +
                    "  cardTitle={}\n" +
                    "  systemMessage={}\n" +
                    "  orderRole={}\n" +
                    "  xyGoodsId={}\n" +
                    "  reminderUrl={}\n" +
                    "  senderUserId={}\n" +
                    "  senderUserName={}\n" +
                    "  senderAppV={}\n" +
                    "  senderOsType={}\n" +
                    "  messageTime={}\n" +
                    "  orderId={}", 
                    message.getXianyuAccountId(),
                    message.getPnmId(),
                    message.getSId(),
                    message.getLwp(),
                    message.getContentType(),
                    message.getMsgContent(),
                    messageData.getCardTitle(),
                    messageData.getSystemMessage(),
                    messageData.getOrderRole(),
                    message.getXyGoodsId(),
                    message.getReminderUrl(),
                    message.getSenderUserId(),
                    message.getSenderUserName(),
                    message.getSenderAppV(),
                    message.getSenderOsType(),
                    message.getMessageTime(),
                    orderId);
            
            ChatMessageReceivedEvent event = new ChatMessageReceivedEvent(this, messageData);
            eventPublisher.publishEvent(event);
            
            log.info("【账号{}】ChatMessageReceivedEvent事件已发布: pnmId={}, orderId={}, cardTitle={}",
                    message.getXianyuAccountId(), message.getPnmId(), orderId, messageData.getCardTitle());
        } catch (Exception e) {
            log.error("【账号{}】发布消息接收事件失败: pnmId={}", 
                    message.getXianyuAccountId(), message.getPnmId(), e);
        }
    }

    /**
     * 从完整解密消息中提取交易信号（订单ID、卡片标题、系统消息标记、买卖角色）
     */
    void populateTradeSignals(ChatMessageData messageData, String completeMsg) {
        String orderId = extractOrderIdFromMessage(completeMsg);
        messageData.setOrderId(orderId);
        if (completeMsg == null || completeMsg.isEmpty()) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> data = objectMapper.readValue(completeMsg, Map.class);
            Object level1Obj = data.get("1");
            if (!(level1Obj instanceof Map<?, ?> level1)) {
                return;
            }

            String direction = extractStringObj(level1.get("7"));
            boolean hasSystemBizTag = false;
            String orderRole = null;

            Object level10Obj = level1.get("10");
            if (level10Obj instanceof Map<?, ?> level10) {
                String bizTag = extractStringObj(level10.get("bizTag"));
                if (bizTag != null && !bizTag.isBlank()) {
                    if (bizTag.contains("SECURITY") || bizTag.contains("taskName") || bizTag.contains("taskId")) {
                        hasSystemBizTag = true;
                    }
                    String roleFromBiz = detectOrderRole(bizTag);
                    if (roleFromBiz != null) {
                        orderRole = roleFromBiz;
                    }
                }
                if (messageData.getOrderId() == null) {
                    String extJson = extractStringObj(level10.get("extJson"));
                    String orderIdFromExt = extractOrderIdFromExtJson(extJson);
                    if (orderIdFromExt != null) {
                        messageData.setOrderId(orderIdFromExt);
                    }
                }
                if (messageData.getOrderId() == null) {
                    String reminderUrl = extractStringObj(level10.get("reminderUrl"));
                    String orderIdFromReminder = extractOrderIdFromUrl(reminderUrl);
                    if (orderIdFromReminder != null) {
                        messageData.setOrderId(orderIdFromReminder);
                    }
                }
                if (messageData.getSenderUserId() == null || messageData.getSenderUserId().isBlank()) {
                    String reminderUrl = extractStringObj(level10.get("reminderUrl"));
                    String peerUserId = extractQueryParam(reminderUrl, "peerUserId");
                    if (peerUserId != null && !peerUserId.isBlank()) {
                        messageData.setSenderUserId(peerUserId);
                    }
                }
            }

            Object level6Obj = level1.get("6");
            if (level6Obj instanceof Map<?, ?> level6) {
                Object level3Obj = level6.get("3");
                if (level3Obj instanceof Map<?, ?> level3) {
                    Object level5Obj = level3.get("5");
                    if (level5Obj instanceof String jsonStr && !jsonStr.isBlank()) {
                        try {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> contentMap = objectMapper.readValue(jsonStr, Map.class);
                            String cardTitle = extractCardTitle(contentMap);
                            if (cardTitle != null && !cardTitle.isBlank()) {
                                messageData.setCardTitle(cardTitle.trim());
                            }
                            String roleFromContent = extractOrderRoleFromCard(contentMap);
                            if (roleFromContent != null) {
                                orderRole = roleFromContent;
                            }
                        } catch (Exception e) {
                            log.debug("解析1.6.3.5卡片信号失败: {}", e.getMessage());
                        }
                    }
                }
            }

            boolean isSystem = "1".equals(direction) || hasSystemBizTag
                    || Integer.valueOf(26).equals(messageData.getContentType())
                    || Integer.valueOf(32).equals(messageData.getContentType())
                    || Integer.valueOf(6).equals(messageData.getContentType());
            if ("2".equals(direction) && !hasSystemBizTag) {
                isSystem = false;
            }
            messageData.setSystemMessage(isSystem);
            messageData.setOrderRole(orderRole);
        } catch (Exception e) {
            log.debug("提取交易信号失败: {}", e.getMessage());
        }
    }
    
    /**
     * 从完整消息中提取订单ID
     */
    private String extractOrderIdFromMessage(String completeMsg) {
        try {
            if (completeMsg == null || completeMsg.isEmpty()) {
                log.debug("📋 提取订单ID: 消息为空");
                return null;
            }
            
            @SuppressWarnings("unchecked")
            Map<String, Object> data = objectMapper.readValue(completeMsg, Map.class);
            
            // 从 1.6.3.5 中提取订单ID
            // 路径: 1.6.3.5 (这是一个JSON字符串，需要再次解析)
            Object level1 = data.get("1");
            if (level1 instanceof Map) {
                Object level6 = ((Map<?, ?>) level1).get("6");
                if (level6 instanceof Map) {
                    Object level3 = ((Map<?, ?>) level6).get("3");
                    if (level3 instanceof Map) {
                        Object level5 = ((Map<?, ?>) level3).get("5");
                        if (level5 instanceof String) {
                            String jsonStr = (String) level5;
                            log.debug("📋 提取订单ID: 找到字段1.6.3.5={}", jsonStr.length() > 200 ? jsonStr.substring(0, 200) + "..." : jsonStr);
                            
                            try {
                                // 解析嵌套的JSON字符串
                                @SuppressWarnings("unchecked")
                                Map<String, Object> contentMap = objectMapper.readValue(jsonStr, Map.class);
                                
                                // 方法1: 从 dxCard.item.main.exContent.button.targetUrl 中提取
                                String orderId = extractOrderIdFromDxCard(contentMap);
                                if (orderId != null) {
                                    return orderId;
                                }
                                
                                // 方法2: 从 dynamicOperation.changeContent.dxCard.item.main.exContent.button.targetUrl 中提取（旧方法）
                                orderId = extractOrderIdFromDynamicOperation(contentMap);
                                if (orderId != null) {
                                    return orderId;
                                }
                                
                            } catch (Exception e) {
                                log.warn("⚠️ 解析字段1.6.3.5的JSON失败", e);
                            }
                        } else {
                            log.debug("⚠️ 字段1.6.3.5不是字符串类型");
                        }
                    } else {
                        log.debug("⚠️ 字段1.6.3不存在或不是Map类型");
                    }
                } else {
                    log.debug("⚠️ 字段1.6不存在或不是Map类型");
                }
            } else {
                log.debug("⚠️ 字段1不存在或不是Map类型");
            }
            
            return null;
        } catch (Exception e) {
            log.error("❌ 提取订单ID失败", e);
            return null;
        }
    }
    
    /**
     * 从 dxCard.item.main.exContent.button.targetUrl 中提取订单ID
     * 新方法：适用于 contentType=26 的消息
     */
    private String extractOrderIdFromDxCard(Map<String, Object> contentMap) {
        return extractOrderIdFromDxCardNode(contentMap.get("dxCard"));
    }

    /**
     * 从 dynamicOperation.changeContent.dxCard 中提取订单ID
     * 适用于 contentType=32 或卡片更新消息
     */
    private String extractOrderIdFromDynamicOperation(Map<String, Object> contentMap) {
        try {
            Object dynamicOp = contentMap.get("dynamicOperation");
            if (dynamicOp instanceof Map<?, ?> dynamicMap) {
                Object changeContent = dynamicMap.get("changeContent");
                if (changeContent instanceof Map<?, ?> changeMap) {
                    return extractOrderIdFromDxCardNode(changeMap.get("dxCard"));
                }
            }
        } catch (Exception e) {
            log.debug("从dynamicOperation提取订单ID失败: {}", e.getMessage());
        }
        return null;
    }

    private String extractOrderIdFromDxCardNode(Object dxCard) {
        try {
            if (!(dxCard instanceof Map<?, ?> dxCardMap)) {
                return null;
            }
            Object item = dxCardMap.get("item");
            if (!(item instanceof Map<?, ?> itemMap)) {
                return null;
            }
            Object main = itemMap.get("main");
            if (!(main instanceof Map<?, ?> mainMap)) {
                return null;
            }
            Object exContent = mainMap.get("exContent");
            if (exContent instanceof Map<?, ?> exContentMap) {
                Object button = exContentMap.get("button");
                if (button instanceof Map<?, ?> buttonMap) {
                    String targetUrl = extractStringObj(buttonMap.get("targetUrl"));
                    if (targetUrl != null) {
                        String orderId = extractOrderIdFromUrl(targetUrl);
                        if (orderId != null) {
                            return orderId;
                        }
                    }
                }
            }
            String mainTargetUrl = extractStringObj(mainMap.get("targetUrl"));
            if (mainTargetUrl != null) {
                return extractOrderIdFromUrl(mainTargetUrl);
            }
        } catch (Exception e) {
            log.debug("从dxCard节点提取订单ID失败: {}", e.getMessage());
        }
        return null;
    }

    private String extractCardTitle(Map<String, Object> contentMap) {
        String title = extractTitleFromDxCardNode(contentMap.get("dxCard"));
        if (title != null && !title.isBlank()) {
            return title;
        }
        Object dynamicOp = contentMap.get("dynamicOperation");
        if (dynamicOp instanceof Map<?, ?> dynamicMap) {
            Object changeContent = dynamicMap.get("changeContent");
            if (changeContent instanceof Map<?, ?> changeMap) {
                return extractTitleFromDxCardNode(changeMap.get("dxCard"));
            }
        }
        return null;
    }

    private String extractTitleFromDxCardNode(Object dxCard) {
        if (!(dxCard instanceof Map<?, ?> dxCardMap)) return null;
        Object item = dxCardMap.get("item");
        if (!(item instanceof Map<?, ?> itemMap)) return null;
        Object main = itemMap.get("main");
        if (!(main instanceof Map<?, ?> mainMap)) return null;
        Object exContent = mainMap.get("exContent");
        if (!(exContent instanceof Map<?, ?> exContentMap)) return null;
        return extractStringObj(exContentMap.get("title"));
    }

    private String extractOrderRoleFromCard(Map<String, Object> contentMap) {
        String role = extractRoleFromDxCardNode(contentMap.get("dxCard"));
        if (role != null) return role;
        Object dynamicOp = contentMap.get("dynamicOperation");
        if (dynamicOp instanceof Map<?, ?> dynamicMap) {
            Object changeContent = dynamicMap.get("changeContent");
            if (changeContent instanceof Map<?, ?> changeMap) {
                return extractRoleFromDxCardNode(changeMap.get("dxCard"));
            }
        }
        return null;
    }

    private String extractRoleFromDxCardNode(Object dxCard) {
        if (!(dxCard instanceof Map<?, ?> dxCardMap)) return null;
        Object item = dxCardMap.get("item");
        if (!(item instanceof Map<?, ?> itemMap)) return null;
        Object main = itemMap.get("main");
        if (!(main instanceof Map<?, ?> mainMap)) return null;
        String mainTargetUrl = extractStringObj(mainMap.get("targetUrl"));
        String role = detectOrderRole(mainTargetUrl);
        if (role != null) return role;
        Object exContent = mainMap.get("exContent");
        if (exContent instanceof Map<?, ?> exContentMap) {
            Object button = exContentMap.get("button");
            if (button instanceof Map<?, ?> buttonMap) {
                String buttonUrl = extractStringObj(buttonMap.get("targetUrl"));
                return detectOrderRole(buttonUrl);
            }
        }
        return null;
    }

    private String detectOrderRole(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String lower = raw.toLowerCase();
        if (lower.contains("role=buyer") || lower.contains("orderrole=buyer") || lower.contains("buyer_order") || lower.contains("\"role\":\"buyer\"")) {
            return "buyer";
        }
        if (lower.contains("role=seller") || lower.contains("orderrole=seller") || lower.contains("seller_order") || lower.contains("\"role\":\"seller\"")) {
            return "seller";
        }
        return null;
    }

    private String extractOrderIdFromExtJson(String extJson) {
        if (extJson == null || extJson.isBlank()) return null;
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> extMap = objectMapper.readValue(extJson, Map.class);
            String updateKey = extractStringObj(extMap.get("updateKey"));
            if (updateKey != null && !updateKey.isBlank()) {
                String[] parts = updateKey.split(":");
                if (parts.length >= 2) {
                    if (parts[1].matches("\\d{10,}")) {
                        return parts[1];
                    }
                    if (parts[0].matches("\\d{10,}")) {
                        return parts[0];
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String extractQueryParam(String url, String key) {
        if (url == null || url.isEmpty() || key == null) return null;
        String token = key + "=";
        int idx = url.indexOf(token);
        if (idx == -1) return null;
        int start = idx + token.length();
        int end = url.indexOf('&', start);
        return end == -1 ? url.substring(start) : url.substring(start, end);
    }

    private String extractStringObj(Object value) {
        return value != null ? value.toString() : null;
    }
    
    /**
     * 从URL中提取订单ID
     * 支持两种格式：
     * 1. orderId=4502258607179022847
     * 2. id=4502258607179022847
     */
    private String extractOrderIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }
        
        try {
            // 优先尝试提取 orderId 参数
            int orderIdIndex = url.indexOf("orderId=");
            if (orderIdIndex != -1) {
                int startIndex = orderIdIndex + 8;
                int endIndex = url.indexOf("&", startIndex);
                
                String orderId;
                if (endIndex == -1) {
                    orderId = url.substring(startIndex);
                } else {
                    orderId = url.substring(startIndex, endIndex);
                }
                
                log.info("✅ 成功提取订单ID: orderId={}", orderId);
                return orderId;
            }
            
            // 尝试提取 id 参数
            int idIndex = url.indexOf("id=");
            if (idIndex != -1) {
                int startIndex = idIndex + 3;
                int endIndex = url.indexOf("&", startIndex);
                
                String orderId;
                if (endIndex == -1) {
                    orderId = url.substring(startIndex);
                } else {
                    orderId = url.substring(startIndex, endIndex);
                }
                
                log.info("✅ 成功提取订单ID: id={}", orderId);
                return orderId;
            }
            
            log.warn("⚠️ URL中未找到orderId或id参数: {}", url);
            return null;
            
        } catch (Exception e) {
            log.error("❌ 从URL提取订单ID失败: {}", url, e);
            return null;
        }
    }
    
    /**
     * 格式化JSON字符串（美化输出）
     */
    private String formatJson(String json) {
        try {
            Object obj = objectMapper.readValue(json, Object.class);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(obj);
        } catch (Exception e) {
            // 如果格式化失败，返回原始字符串
            return json;
        }
    }
    
    /**
     * 从reminder_url中提取itemId（商品ID）
     */
    private String extractItemIdFromUrl(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }
        
        try {
            int itemIdIndex = url.indexOf("itemId=");
            if (itemIdIndex == -1) {
                return null;
            }
            
            int startIndex = itemIdIndex + 7;
            int endIndex = url.indexOf("&", startIndex);
            
            if (endIndex == -1) {
                return url.substring(startIndex);
            } else {
                return url.substring(startIndex, endIndex);
            }
        } catch (Exception e) {
            return null;
        }
    }
    
    /**
     * 从Map中提取字符串值
     */
    private String extractString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value != null ? value.toString() : null;
    }
    
    /**
     * 从Map中提取整数值
     */
    private Integer extractInteger(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (Exception e) {
            return null;
        }
    }
    
    /**
     * 从Map中提取长整数值
     */
    private Long extractLong(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (Exception e) {
            return null;
        }
    }
    
    /**
     * 同步包消息参数
     */
    @Data
    public static class SyncMessageParams {
        private List<Object> dataList;
        private int messageCount;
    }
}
