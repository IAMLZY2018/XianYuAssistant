package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoReplyRecord;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoReplyRecordMapper;
import com.feijimiao.xianyuassistant.service.AutoDeliveryService;
import com.feijimiao.xianyuassistant.enums.WsSendStatus;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.EmailNotifyService;
import com.feijimiao.xianyuassistant.service.OrderDeliveryLockRegistry;
import com.feijimiao.xianyuassistant.service.OrderReconciliationService;
import com.feijimiao.xianyuassistant.service.OrderService;
import com.feijimiao.xianyuassistant.service.WebSocketService;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryContext;
import com.feijimiao.xianyuassistant.service.delivery.DeliveryStrategyResolver;
import com.feijimiao.xianyuassistant.service.delivery.OrderDetailFetcher;
import com.feijimiao.xianyuassistant.utils.HumanLikeDelayUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * 自动发货服务实现类（编排层）
 *
 * <p>负责发货流程的编排，具体逻辑委托给 delivery 包下的组件：</p>
 * <ul>
 *   <li>{@link OrderDetailFetcher} - 订单详情获取与解析</li>
 *   <li>{@link DeliveryStrategyResolver} - 发货内容策略解析（文本/卡密/自定义）</li>
 * </ul>
 */
@Slf4j
@Service
public class AutoDeliveryServiceImpl implements AutoDeliveryService {

    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final Duration IMAGE_FETCH_TIMEOUT = Duration.ofSeconds(5);
    private static final HttpClient IMAGE_PROBE_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(IMAGE_FETCH_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();
    
    @Autowired
    private XianyuGoodsConfigMapper goodsConfigMapper;
    
    @Autowired
    private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;
    
    @Autowired
    private XianyuGoodsOrderMapper orderMapper;
    
    @Autowired
    private XianyuGoodsAutoReplyRecordMapper autoReplyRecordMapper;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuKamiConfigMapper kamiConfigMapper;
    
    @Lazy
    @Autowired
    private WebSocketService webSocketService;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.SentMessageSaveService sentMessageSaveService;

    @Autowired
    private EmailNotifyService emailNotifyService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderReconciliationService reconciliationService;

    @Autowired
    private AccountMtopPacer accountMtopPacer;

    @Autowired
    private AccountRiskGuardService riskGuardService;

    @Autowired
    @Qualifier("taskExecutor")
    private Executor taskExecutor;

    @Autowired
    private OrderDetailFetcher orderDetailFetcher;

    @Autowired
    private DeliveryStrategyResolver deliveryStrategyResolver;
    
    @Override
    public XianyuGoodsConfig getGoodsConfig(Long accountId, String xyGoodsId) {
        return goodsConfigMapper.selectByAccountAndGoodsId(accountId, xyGoodsId);
    }
    
    @Override
    public XianyuGoodsAutoDeliveryConfig getAutoDeliveryConfig(Long accountId, String xyGoodsId) {
        return autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId);
    }
    
    @Override
    public void saveOrUpdateGoodsConfig(XianyuGoodsConfig config) {
        XianyuGoodsConfig existing = goodsConfigMapper.selectByAccountAndGoodsId(
                config.getXianyuAccountId(), config.getXyGoodsId());
        
        if (existing == null) {
            goodsConfigMapper.insert(config);
        } else {
            config.setId(existing.getId());
            goodsConfigMapper.update(config);
        }
    }
    
    @Override
    public void saveOrUpdateAutoDeliveryConfig(XianyuGoodsAutoDeliveryConfig config) {
        KamiConfigOwnershipValidator.validate(config.getXianyuAccountId(), config.getDeliveryMode(),
                config.getKamiConfigIds(), kamiConfigMapper);
        String skuId = config.getSkuId();
        if (skuId != null && skuId.isEmpty()) {
            skuId = null;
            config.setSkuId(null);
        }
        XianyuGoodsAutoDeliveryConfig existingConfig;
        if (skuId != null) {
            existingConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdAndSkuId(
                    config.getXianyuAccountId(), config.getXyGoodsId(), skuId);
        } else {
            existingConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(
                    config.getXianyuAccountId(), config.getXyGoodsId());
        }
        
        if (existingConfig == null) {
            autoDeliveryConfigMapper.insert(config);
        } else {
            config.setId(existingConfig.getId());
            autoDeliveryConfigMapper.updateById(config);
        }
    }
    
    @Override
    public void recordAutoDelivery(Long accountId, String xyGoodsId, String buyerUserId, String buyerUserName, String content, Integer state) {
        recordAutoDelivery(accountId, xyGoodsId, buyerUserId, buyerUserName, content, state, null, null);
    }
    
    public void recordAutoDelivery(Long accountId, String xyGoodsId, String buyerUserId, String buyerUserName, 
                                   String content, Integer state, String pnmId, String orderId) {
        XianyuGoodsOrder record = new XianyuGoodsOrder();
        record.setXianyuAccountId(accountId);
        record.setXyGoodsId(xyGoodsId);
        record.setBuyerUserId(buyerUserId);
        record.setBuyerUserName(buyerUserName);
        record.setContent(content);
        record.setState(state);
        record.setPnmId(pnmId != null ? pnmId : "");
        record.setOrderId(orderId != null ? orderId : "");
        record.setConfirmState(0);
        
        orderMapper.insert(record);
    }
    
    @Override
    public void handleAutoDelivery(Long accountId, String xyGoodsId, String sId, String buyerUserId, String buyerUserName) {
        handleAutoDelivery(accountId, xyGoodsId, sId, buyerUserId, buyerUserName, null);
    }
    
    public void handleAutoDelivery(Long accountId, String xyGoodsId, String sId, String buyerUserId, String buyerUserName, String orderId) {
        try {
            log.info("【账号{}】处理自动发货: xyGoodsId={}, sId={}, buyerUserId={}, buyerUserName={}, orderId={}", 
                    accountId, xyGoodsId, sId, buyerUserId, buyerUserName, orderId);
            
            XianyuGoodsConfig goodsConfig = getGoodsConfig(accountId, xyGoodsId);
            if (goodsConfig == null || goodsConfig.getXianyuAutoDeliveryOn() != 1) {
                log.info("【账号{}】商品未开启自动发货: xyGoodsId={}", accountId, xyGoodsId);
                return;
            }
            
            XianyuGoodsAutoDeliveryConfig deliveryConfig = getAutoDeliveryConfig(accountId, xyGoodsId);
            if (deliveryConfig == null || deliveryConfig.getAutoDeliveryContent() == null || 
                    deliveryConfig.getAutoDeliveryContent().isEmpty()) {
                log.warn("【账号{}】商品未配置自动发货内容: xyGoodsId={}", accountId, xyGoodsId);
                recordAutoDelivery(accountId, xyGoodsId, buyerUserId, buyerUserName, null, 0, null, orderId);
                return;
            }
            
            String content = deliveryConfig.getAutoDeliveryContent();
            log.info("【账号{}】准备发送自动发货消息: contentLength={}", accountId, content.length());

            HumanLikeDelayUtils.mediumDelay();
            HumanLikeDelayUtils.thinkingDelay();
            HumanLikeDelayUtils.typingDelay(content.length());
            
            String cid = sId.replace("@goofish", "");
            String toId = cid;

            if (orderId != null && reconciliationService.hasUncertainWsSend(accountId, orderId)) {
                log.warn("【账号{}】订单发货结果待人工核对，跳过重复发送: orderId={}", accountId, orderId);
                return;
            }
            accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.WS_SEND);
            WsSendStatus sendStatus = webSocketService.sendMessageAwaitAck(accountId, cid, toId, content);
            boolean success = sendStatus == WsSendStatus.ACK_OK;
            if (sendStatus == WsSendStatus.ACK_TIMEOUT && orderId != null) {
                reconciliationService.recordUncertainWsSend(accountId, orderId, "自动发货消息 ACK 超时");
            }
            
            recordAutoDelivery(accountId, xyGoodsId, buyerUserId, buyerUserName, content, success ? 1 : 0, null, orderId);
            
            if (success) {
                log.info("【账号{}】自动发货成功: xyGoodsId={}, buyerUserName={}, contentLength={}",
                        accountId, xyGoodsId, buyerUserName, content.length());
                sentMessageSaveService.saveAiAssistantReply(accountId, cid, toId, content, xyGoodsId);
            } else {
                log.error("【账号{}】自动发货失败: xyGoodsId={}", accountId, xyGoodsId);
            }
            
        } catch (Exception e) {
            log.error("【账号{}】自动发货异常: xyGoodsId={}", accountId, xyGoodsId, e);
            recordAutoDelivery(accountId, xyGoodsId, buyerUserId, buyerUserName, null, 0, null, orderId);
        }
    }
    
    @Override
    public void handleAutoReply(Long accountId, String xyGoodsId, String sId, String buyerMessage) {
        log.info("【账号{}】自动回复功能已移除: xyGoodsId={}", accountId, xyGoodsId);
    }
    
    private void recordAutoReply(Long accountId, String xyGoodsId, String buyerMessage, 
                                  String replyContent, String matchedKeyword, Integer state) {
        try {
            XianyuGoodsAutoReplyRecord record = new XianyuGoodsAutoReplyRecord();
            record.setXianyuAccountId(accountId);
            record.setXyGoodsId(xyGoodsId);
            record.setBuyerMessage(buyerMessage);
            record.setReplyContent(replyContent);
            record.setMatchedKeyword(matchedKeyword);
            record.setState(state);
            
            autoReplyRecordMapper.insert(record);
        } catch (Exception e) {
            log.error("【账号{}】记录自动回复失败", accountId, e);
        }
    }
    
    @Override
    public com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordRespDTO getAutoDeliveryRecords(
            com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordReqDTO reqDTO) {
        
        Long accountId = reqDTO.getXianyuAccountId();
        String xyGoodsId = reqDTO.getXyGoodsId();
        String keyword = reqDTO.getKeyword();
        int pageNum = reqDTO.getPageNum() != null ? reqDTO.getPageNum() : 1;
        int pageSize = reqDTO.getPageSize() != null ? reqDTO.getPageSize() : 20;
        
        int offset = (pageNum - 1) * pageSize;
        
        List<XianyuGoodsOrder> records = orderMapper.selectByAccountIdWithPage(
                accountId, xyGoodsId, keyword, pageSize, offset);
        
        long total = orderMapper.countByAccountId(accountId, xyGoodsId, keyword);
        
        List<com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordDTO> recordDTOs = new ArrayList<>();
        for (XianyuGoodsOrder record : records) {
            com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordDTO dto = 
                    new com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordDTO();
            dto.setId(record.getId());
            dto.setXianyuAccountId(record.getXianyuAccountId());
            dto.setXyGoodsId(record.getXyGoodsId());
            dto.setGoodsTitle(record.getGoodsTitle());
            dto.setBuyerUserName(record.getBuyerUserName());
            dto.setContent(record.getContent());
            dto.setState(record.getState());
            dto.setConfirmState(record.getConfirmState());
            dto.setOrderId(record.getOrderId());
            dto.setSkuName(record.getSkuName());
            dto.setOrderCreateTime(record.getOrderCreateTime());
            dto.setPaySuccessTime(record.getPaySuccessTime());
            dto.setConsignTime(record.getConsignTime());
            dto.setTotalPrice(record.getTotalPrice());
            dto.setBuyNum(record.getBuyNum());
            dto.setCreateTime(record.getCreateTime());
            recordDTOs.add(dto);
        }
        
        com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordRespDTO respDTO = 
                new com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordRespDTO();
        respDTO.setRecords(recordDTOs);
        respDTO.setTotal(total);
        respDTO.setPageNum(pageNum);
        respDTO.setPageSize(pageSize);
        
        return respDTO;
    }

    @Override
    public com.feijimiao.xianyuassistant.common.ResultObject<String> triggerAutoDelivery(
            com.feijimiao.xianyuassistant.controller.dto.TriggerAutoDeliveryReqDTO reqDTO) {
        try {
            Long accountId = reqDTO.getXianyuAccountId();
            String xyGoodsId = reqDTO.getXyGoodsId();
            String orderId = reqDTO.getOrderId();
            Boolean needHumanLikeDelay = reqDTO.getNeedHumanLikeDelay() != null ? reqDTO.getNeedHumanLikeDelay() : false;

            log.info("【账号{}】触发自动发货: xyGoodsId={}, orderId={}, needHumanLikeDelay={}", 
                    accountId, xyGoodsId, orderId, needHumanLikeDelay);

            XianyuGoodsOrder record = orderMapper.selectByOrderId(accountId, xyGoodsId, orderId);
            if (record == null) {
                log.warn("【账号{}】发货记录不存在: orderId={}", accountId, orderId);
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("发货记录不存在");
            }

            String pnmId = record.getPnmId();
            if (pnmId == null || pnmId.isEmpty()) {
                log.warn("【账号{}】发货记录没有pnmId: orderId={}", accountId, orderId);
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("发货记录没有pnmId");
            }

            Long recordId = record.getId();
            String sId = record.getSid() != null ? record.getSid() : record.getBuyerUserId() + "@goofish";
            String buyerUserName = record.getBuyerUserName();

            XianyuGoodsConfig goodsConfig = goodsConfigMapper.selectByAccountAndGoodsId(accountId, xyGoodsId);
            if (goodsConfig == null || goodsConfig.getXianyuAutoDeliveryOn() != 1) {
                log.info("【账号{}】商品未开启自动发货: xyGoodsId={}", accountId, xyGoodsId);
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("商品未开启自动发货");
            }

            executeDelivery(recordId, accountId, xyGoodsId, sId, orderId, buyerUserName, needHumanLikeDelay);

            XianyuGoodsOrder updatedRecord = orderMapper.selectByOrderId(accountId, xyGoodsId, orderId);
            if (updatedRecord != null && updatedRecord.getState() == 1) {
                return com.feijimiao.xianyuassistant.common.ResultObject.success("触发自动发货成功");
            } else {
                String failReason = updatedRecord != null ? updatedRecord.getFailReason() : "未知错误";
                return com.feijimiao.xianyuassistant.common.ResultObject.failed(failReason != null ? failReason : "发货失败");
            }

        } catch (Exception e) {
            log.error("【账号{}】触发自动发货失败: xyGoodsId={}, orderId={}", 
                    reqDTO.getXianyuAccountId(), reqDTO.getXyGoodsId(), reqDTO.getOrderId(), e);
            return com.feijimiao.xianyuassistant.common.ResultObject.failed("触发自动发货失败: " + e.getMessage());
        }
    }

    @Override
    public void executeDelivery(Long recordId, Long accountId, String xyGoodsId, String sId, String orderId, String buyerUserName, boolean needHumanLikeDelay) {
        if (orderId == null || orderId.isBlank()) {
            updateRecordState(recordId, -1, null, "订单ID为空，无法进行并发安全发货");
            return;
        }
        try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(accountId, orderId)) {
            XianyuGoodsOrder latest = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
            if (latest == null) {
                latest = orderMapper.selectByOrderId(accountId, xyGoodsId, orderId);
            }
            if (latest != null && Integer.valueOf(1).equals(latest.getState())) {
                log.info("【账号{}】订单已完成发货，跳过重复执行: orderId={}", accountId, orderId);
                return;
            }
            if (reconciliationService.hasUncertainWsSend(accountId, orderId)) {
                updateRecordState(recordId, -1, null, "WS 发货 ACK 结果不确定，需人工核对");
                return;
            }
            String cid = normalizeGoofishId(sId);
            String buyerUserId = resolveBuyerToId(latest, cid);
            executeDeliveryLocked(recordId, accountId, xyGoodsId, sId, orderId, buyerUserName,
                    needHumanLikeDelay, buyerUserId);
        }
    }

    private void executeDeliveryLocked(Long recordId, Long accountId, String xyGoodsId, String sId,
                                       String orderId, String buyerUserName, boolean needHumanLikeDelay,
                                       String buyerUserId) {
        try {
            log.info("【账号{}】开始执行自动发货: recordId={}, xyGoodsId={}, orderId={}", accountId, recordId, xyGoodsId, orderId);

            XianyuGoodsConfig goodsConfig = goodsConfigMapper.selectByAccountAndGoodsId(accountId, xyGoodsId);
            if (goodsConfig == null || goodsConfig.getXianyuAutoDeliveryOn() == null || goodsConfig.getXianyuAutoDeliveryOn() != 1) {
                log.warn("【账号{}】商品未开启自动发货: xyGoodsId={}", accountId, xyGoodsId);
                updateRecordState(recordId, -1, null, "商品未开启自动发货");
                return;
            }

            OrderDetailFetcher.OrderDetailInfo orderDetail = orderDetailFetcher.fetch(accountId, xyGoodsId, orderId);
            if (orderDetail == null && orderId != null && !orderId.isEmpty()) {
                log.warn("【账号{}】获取订单详情失败(可能Cookie过期或API异常)，中断发货: orderId={}", accountId, orderId);
                String failReason = "获取订单详情失败(可能Cookie过期)，请检查Cookie状态";
                updateRecordState(recordId, -1, null, failReason);
                emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, failReason);
                return;
            }
            String orderSkuId = orderDetail != null ? orderDetail.skuId : null;
            int buyNum = (orderDetail != null && orderDetail.buyNum != null && orderDetail.buyNum > 0) ? orderDetail.buyNum : 1;
            log.info("【账号{}】订单SKU: orderId={}, skuId={}, buyNum={}", accountId, orderId, orderSkuId, buyNum);

            if (orderDetail != null) {
                orderMapper.updateOrderDetail(recordId, orderDetail.buyerUserName, orderDetail.orderCreateTime, orderDetail.paySuccessTime, orderDetail.consignTime, orderDetail.skuName, orderDetail.goodsTitle, orderDetail.totalPrice, orderDetail.buyNum);
            }

            XianyuGoodsAutoDeliveryConfig deliveryConfig = null;
            if (orderSkuId != null && !orderSkuId.isEmpty()) {
                deliveryConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdAndSkuId(accountId, xyGoodsId, orderSkuId);
            }
            if (deliveryConfig == null) {
                deliveryConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId);
            }

            if (deliveryConfig == null) {
                log.warn("【账号{}】商品无匹配的发货配置: xyGoodsId={}, skuId={}", accountId, xyGoodsId, orderSkuId);
                updateRecordState(recordId, -1, null, "无匹配的发货配置");
                return;
            }

            int deliveryMode = deliveryConfig.getDeliveryMode() != null ? deliveryConfig.getDeliveryMode() : 1;
            String cid = normalizeGoofishId(sId);
            String toId = resolveBuyerToId(buyerUserId, cid);
            boolean wsConnected = webSocketService.isConnected(accountId);
            boolean anySuccess = false;
            boolean dummyDeliveryConfirmed = false;
            StringBuilder allContent = new StringBuilder();

            DeliveryContext ctx = DeliveryContext.builder()
                    .recordId(recordId)
                    .accountId(accountId)
                    .xyGoodsId(xyGoodsId)
                    .sId(sId)
                    .orderId(orderId)
                    .buyerUserName(buyerUserName)
                    .deliveryConfig(deliveryConfig)
                    .build();

            if (!wsConnected) {
                log.info("【账号{}】WebSocket未连接，使用虚拟发货API: orderId={}", accountId, orderId);
                StringBuilder combinedContent = new StringBuilder();
                for (int i = 0; i < buyNum; i++) {
                    String piece = deliveryStrategyResolver.resolve(deliveryMode, ctx);
                    if (piece == null) {
                        String failMsg = deliveryMode == 1 ? "未配置发货内容" : (deliveryMode == 2 ? "卡密库存不足，无可用卡密" : "未知的发货模式: " + deliveryMode);
                        log.warn("【账号{}】发货内容解析失败: {}", accountId, failMsg);
                        updateRecordState(recordId, -1, null, failMsg);
                        emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, failMsg);
                        return;
                    }
                    if (combinedContent.length() > 0) combinedContent.append("\n");
                    combinedContent.append(piece);
                }
                String content = combinedContent.toString();

                List<String> imageUrls = new ArrayList<>();
                String imageUrlStr = deliveryConfig.getAutoDeliveryImageUrl();
                if (imageUrlStr != null && !imageUrlStr.trim().isEmpty()) {
                    for (String url : imageUrlStr.split(",")) {
                        String trimmed = url.trim();
                        if (!trimmed.isEmpty()) imageUrls.add(trimmed);
                    }
                }

                accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.INTERACTIVE);
                String deliveryResult = orderService.consignDummyDelivery(accountId, orderId, content, imageUrls);
                if (deliveryResult != null) {
                    anySuccess = true;
                    dummyDeliveryConfirmed = true;
                    allContent.append(content);
                    log.info("【账号{}】✅ 虚拟发货API成功: recordId={}, result={}", accountId, recordId, deliveryResult);
                    sentMessageSaveService.saveAiAssistantReply(accountId, cid, toId, content, xyGoodsId);
                    orderMapper.updateConfirmState(accountId, orderId);
                } else {
                    log.error("【账号{}】❌ 虚拟发货API失败: recordId={}", accountId, recordId);
                    updateRecordState(recordId, -1, content, "虚拟发货API失败");
                    emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, "虚拟发货API失败");
                    return;
                }
            } else {

            int sentImageCount = sendDeliveryImages(accountId, xyGoodsId, cid, toId, deliveryConfig, needHumanLikeDelay);
            if (sentImageCount > 0 && needHumanLikeDelay) {
                HumanLikeDelayUtils.thinkingDelay();
            }

            for (int i = 0; i < buyNum; i++) {
                log.info("【账号{}】发货第{}/{}次: orderId={}", accountId, i + 1, buyNum, orderId);

                String content = deliveryStrategyResolver.resolve(deliveryMode, ctx);

                if (content == null) {
                    String failMsg = deliveryMode == 1 ? "未配置发货内容" : (deliveryMode == 2 ? "卡密库存不足，无可用卡密" : "未知的发货模式: " + deliveryMode);
                    log.warn("【账号{}】发货内容解析失败: {}", accountId, failMsg);
                    updateRecordState(recordId, -1, null, failMsg);
                    emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, failMsg);
                    return;
                }

                if (needHumanLikeDelay) {
                    if (i > 0) {
                        HumanLikeDelayUtils.thinkingDelay();
                    }
                    HumanLikeDelayUtils.mediumDelay();
                    HumanLikeDelayUtils.thinkingDelay();
                    HumanLikeDelayUtils.typingDelay(content.length());
                }

                log.info("【账号{}】准备发送发货文本[{}/{}]: content长度={}, deliveryMode={}", accountId, i + 1, buyNum, content.length(), deliveryMode);
                accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.WS_SEND);
                WsSendStatus sendStatus = webSocketService.sendMessageAwaitAck(accountId, cid, toId, content);
                if (sendStatus == WsSendStatus.ACK_TIMEOUT) {
                    String failReason = deliveryMode == 2
                            ? "卡密发货 ACK 超时，需人工核对；系统不会重发卡密"
                            : "发货消息 ACK 超时，需人工核对是否已送达；系统已暂停自动重发";
                    String reconciliationReason = deliveryMode == 2
                            ? failReason
                            : "自动发货消息 ACK 超时";
                    reconciliationService.recordUncertainWsSend(accountId, orderId, reconciliationReason);
                    updateRecordState(recordId, -1, null, failReason);
                    return;
                }
                boolean success = sendStatus == WsSendStatus.ACK_OK;

                if (success && needHumanLikeDelay) {
                    HumanLikeDelayUtils.thinkingDelay();
                }

                if (success) {
                    anySuccess = true;
                    if (allContent.length() > 0) allContent.append("\n");
                    allContent.append(content);
                    log.info("【账号{}】✅ 发货成功[{}/{}]: recordId={}, deliveryMode={}", accountId, i + 1, buyNum, recordId, deliveryMode);
                    sentMessageSaveService.saveAiAssistantReply(accountId, cid, toId, content, xyGoodsId);
                } else {
                    log.error("【账号{}】❌ 发货失败[{}/{}]: recordId={}", accountId, i + 1, buyNum, recordId);
                    if (i == 0) {
                        updateRecordState(recordId, -1, content, "消息发送失败");
                        emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, "消息发送失败");
                        return;
                    }
                    reconciliationService.recordUncertainWsSend(accountId, orderId, "部分发货内容已确认，后续消息发送失败");
                    updateRecordState(recordId, -1, allContent.toString(), "部分发货失败，需人工核对");
                    emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, "部分发货失败，需人工核对");
                    return;
                }
            }

            } // end else (wsConnected)

            if (anySuccess) {
                updateRecordState(recordId, 1, allContent.toString(), null);
                XianyuGoodsAutoDeliveryConfig baseConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId);
                boolean autoConfirm = !dummyDeliveryConfirmed
                        && isAutoConfirmShipmentEnabled(baseConfig, deliveryConfig);
                if (autoConfirm) {
                    log.info("【账号{}】检测到自动确认发货开关已开启，准备自动确认发货: orderId={}", accountId, orderId);
                    executeAutoConfirmShipment(accountId, orderId);
                }
            }

        } catch (Exception e) {
            log.error("【账号{}】执行自动发货异常: recordId={}, xyGoodsId={}", accountId, recordId, xyGoodsId, e);
            String failReason = "发货异常: " + e.getMessage();
            updateRecordState(recordId, -1, null, failReason);
            emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, failReason);
        }
    }

    private int sendDeliveryImages(Long accountId, String xyGoodsId, String cid, String toId,
                                   XianyuGoodsAutoDeliveryConfig deliveryConfig, boolean needHumanLikeDelay) {
        String imageUrlStr = deliveryConfig.getAutoDeliveryImageUrl();
        if (imageUrlStr == null || imageUrlStr.trim().isEmpty()) {
            return 0;
        }

        List<String> imageUrls = new ArrayList<>();
        for (String url : imageUrlStr.split(",")) {
            String trimmed = url.trim();
            if (!trimmed.isEmpty()) {
                imageUrls.add(trimmed);
            }
            if (imageUrls.size() >= 3) {
                break;
            }
        }

        int sentCount = 0;
        for (int i = 0; i < imageUrls.size(); i++) {
            try {
                String url = imageUrls.get(i);
                if (i > 0) {
                    if (needHumanLikeDelay) {
                        HumanLikeDelayUtils.thinkingDelay();
                    } else {
                        try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                }
                accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.WS_SEND);
                int[] dimensions = resolveImageDimensions(url);
                WsSendStatus imageStatus = webSocketService.sendImageMessageAwaitAck(
                        accountId, cid, toId, url, dimensions[0], dimensions[1]);
                if (imageStatus == WsSendStatus.ACK_OK) {
                    sentCount++;
                    log.info("【账号{}】自动发货图片[{}/{}]发送成功: xyGoodsId={}",
                            accountId, i + 1, imageUrls.size(), xyGoodsId);
                    sentMessageSaveService.saveManualImageReply(accountId, cid, toId, url, xyGoodsId);
                } else {
                    log.warn("【账号{}】自动发货图片[{}/{}]发送失败，继续执行文本发货: xyGoodsId={}, status={}",
                            accountId, i + 1, imageUrls.size(), xyGoodsId, imageStatus);
                }
            } catch (Exception e) {
                log.error("【账号{}】自动发货图片[{}/{}]发送异常，继续执行文本发货: xyGoodsId={}",
                        accountId, i + 1, imageUrls.size(), xyGoodsId, e);
            }
        }
        return sentCount;
    }

    private String resolveBuyerToId(XianyuGoodsOrder order, String fallbackCid) {
        String buyerUserId = order == null ? "" : normalizeGoofishId(order.getBuyerUserId());
        if (buyerUserId.isEmpty()) {
            log.warn("订单缺少买家用户ID，回退使用会话ID作为接收方: orderId={}",
                    order != null ? order.getOrderId() : null);
            return normalizeGoofishId(fallbackCid);
        }
        return buyerUserId;
    }

    private String resolveBuyerToId(String buyerUserId, String fallbackCid) {
        String resolved = normalizeGoofishId(buyerUserId);
        return resolved.isEmpty() ? normalizeGoofishId(fallbackCid) : resolved;
    }

    private String normalizeGoofishId(String id) {
        if (id == null) {
            return "";
        }
        return id.replace("@goofish", "").trim();
    }

    private boolean isAutoConfirmShipmentEnabled(XianyuGoodsAutoDeliveryConfig baseConfig,
                                                XianyuGoodsAutoDeliveryConfig deliveryConfig) {
        boolean skuEnabled = deliveryConfig != null
                && Integer.valueOf(1).equals(deliveryConfig.getAutoConfirmShipment());
        if (baseConfig != null && baseConfig.getAutoConfirmShipment() != null) {
            if (Integer.valueOf(1).equals(baseConfig.getAutoConfirmShipment())) {
                return true;
            }
            if (skuEnabled) {
                log.warn("检测到自动确认发货开关基础行为关闭但SKU行为开启，按存量数据兼容策略允许触发: xyGoodsId={}, skuId={}",
                        baseConfig.getXyGoodsId(), deliveryConfig.getSkuId());
                return true;
            }
            return false;
        }
        return skuEnabled;
    }

    private int[] resolveImageDimensions(String imageUrl) {
        int[] fallback = {800, 600};
        try {
            URI uri = URI.create(imageUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return fallback;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank() || isBlockedImageHost(host)) {
                return fallback;
            }

            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(IMAGE_FETCH_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<InputStream> response = IMAGE_PROBE_HTTP_CLIENT.send(
                    request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                response.body().close();
                return fallback;
            }
            long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (contentLength > MAX_IMAGE_BYTES) {
                response.body().close();
                return fallback;
            }
            try (InputStream inputStream = response.body()) {
                byte[] bytes = inputStream.readNBytes(MAX_IMAGE_BYTES + 1);
                if (bytes.length > MAX_IMAGE_BYTES) {
                    return fallback;
                }
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
                if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                    return fallback;
                }
                return new int[]{image.getWidth(), image.getHeight()};
            }
        } catch (Exception e) {
            log.debug("解析发货图片宽高失败，使用默认尺寸800x600: {}", e.getClass().getSimpleName());
            return fallback;
        }
    }

    private boolean isBlockedImageHost(String host) {
        String normalizedHost = host.trim().toLowerCase();
        if (normalizedHost.startsWith("[") && normalizedHost.endsWith("]")) {
            normalizedHost = normalizedHost.substring(1, normalizedHost.length() - 1);
        }
        if (normalizedHost.endsWith(".")) {
            normalizedHost = normalizedHost.substring(0, normalizedHost.length() - 1);
        }
        if ("localhost".equals(normalizedHost) || normalizedHost.endsWith(".localhost")) {
            return true;
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(normalizedHost)) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                        || address.isLinkLocalAddress() || address.isSiteLocalAddress()) {
                    return true;
                }
                byte[] bytes = address.getAddress();
                if (bytes.length == 4) {
                    int first = bytes[0] & 0xff;
                    int second = bytes[1] & 0xff;
                    if (first == 127 || first == 10 || first == 0
                            || (first == 172 && second >= 16 && second <= 31)
                            || (first == 192 && second == 168)
                            || (first == 169 && second == 254)) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            return true;
        }
        return false;
    }

    private void executeAutoConfirmShipment(Long accountId, String orderId) {
        if (orderId == null || orderId.isEmpty()) {
            log.warn("【账号{}】订单ID为空，无法自动确认发货", accountId);
            return;
        }
        log.info("【账号{}】提交异步自动确认发货: orderId={}", accountId, orderId);
        try {
            taskExecutor.execute(() -> {
                try {
                    HumanLikeDelayUtils.longDelay();
                    if (!riskGuardService.isOperationAllowed(accountId, "ORDER_CONFIRM")) {
                        reconciliationService.recordPendingReconciliation(accountId, orderId,
                                "confirm_shipment_only", "账号风控状态禁止确认发货");
                        return;
                    }
                    accountMtopPacer.acquireSlotAndWait(String.valueOf(accountId), AccountMtopPacer.PacingTier.BACKGROUND);
                    String result = orderService.confirmShipment(accountId, orderId);
                    if (result != null) {
                        log.info("【账号{}】✅ 自动确认发货成功: orderId={}", accountId, orderId);
                        orderMapper.updateConfirmState(accountId, orderId);
                    } else {
                        log.error("【账号{}】❌ 自动确认发货失败: orderId={}", accountId, orderId);
                        reconciliationService.recordPendingReconciliation(accountId, orderId,
                                "confirm_shipment_only", "自动确认发货接口返回失败");
                    }
                } catch (Exception e) {
                    log.error("【账号{}】自动确认发货异常: orderId={}", accountId, orderId, e);
                    reconciliationService.recordPendingReconciliation(accountId, orderId,
                            "confirm_shipment_only", e.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.error("【账号{}】提交确认发货任务失败，写入补偿: orderId={}", accountId, orderId, e);
            reconciliationService.recordPendingReconciliation(accountId, orderId,
                    "confirm_shipment_only", e.getMessage());
        }
    }

    private void updateRecordState(Long recordId, Integer state, String content, String failReason) {
        try {
            orderMapper.updateStateContentAndFailReason(recordId, state, content, failReason);
        } catch (Exception e) {
            log.error("更新订单状态失败: recordId={}, state={}", recordId, state, e);
        }
    }

    @Override
    public void updateAutoConfirmShipment(Long accountId, String xyGoodsId, Integer autoConfirmShipment) {
        XianyuGoodsAutoDeliveryConfig config = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId);
        if (config == null) {
            config = new XianyuGoodsAutoDeliveryConfig();
            config.setXianyuAccountId(accountId);
            config.setXyGoodsId(xyGoodsId);
            config.setAutoConfirmShipment(autoConfirmShipment);
            autoDeliveryConfigMapper.insert(config);
        } else {
            config.setAutoConfirmShipment(autoConfirmShipment);
            autoDeliveryConfigMapper.updateById(config);
        }
    }

    @Override
    public void updateAutoBargainFreeShipping(Long accountId, String xyGoodsId, Integer autoBargainFreeShipping) {
        XianyuGoodsAutoDeliveryConfig config = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId);
        if (config == null) {
            config = new XianyuGoodsAutoDeliveryConfig();
            config.setXianyuAccountId(accountId);
            config.setXyGoodsId(xyGoodsId);
            config.setAutoBargainFreeShipping(autoBargainFreeShipping);
            autoDeliveryConfigMapper.insert(config);
        } else {
            config.setAutoBargainFreeShipping(autoBargainFreeShipping);
            autoDeliveryConfigMapper.updateById(config);
        }
    }

    @Override
    public void executeBargainFreeShipping(Long recordId, Long accountId, String xyGoodsId, String orderId, String buyerId) {
        if (orderId == null || orderId.isBlank()) {
            log.warn("【账号{}】拼一刀免拼缺少订单ID，跳过: recordId={}, xyGoodsId={}", accountId, recordId, xyGoodsId);
            if (recordId != null) {
                orderMapper.updateBargainStage(recordId, 1, "free_shipping_failed", "免拼阶段缺少订单ID");
            }
            return;
        }
        try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(accountId, orderId)) {
            XianyuGoodsOrder latest = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);
            Long targetRecordId = latest != null ? latest.getId() : recordId;
            if (latest != null) {
                if (Integer.valueOf(1).equals(latest.getState())) {
                    log.info("【账号{}】拼一刀订单已完成发货，跳过免拼: orderId={}", accountId, orderId);
                    return;
                }
                String stage = latest.getBargainStage();
                if ("free_shipping_running".equals(stage)
                        || "free_shipping_succeeded".equals(stage)
                        || "ready".equals(stage)) {
                    log.info("【账号{}】拼一刀订单已处于阶段({})，跳过重复免拼: orderId={}", accountId, stage, orderId);
                    return;
                }
            }

            if (buyerId == null || buyerId.isBlank()) {
                String failReason = "免拼发货缺少买家ID，无法调用免拼接口";
                log.warn("【账号{}】{}: orderId={}, xyGoodsId={}", accountId, failReason, orderId, xyGoodsId);
                if (targetRecordId != null) {
                    orderMapper.updateBargainStage(targetRecordId, 1, "free_shipping_failed", failReason);
                }
                return;
            }

            if (targetRecordId != null) {
                orderMapper.updateBargainStage(targetRecordId, 1, "free_shipping_running", null);
            }

            if (!riskGuardService.isOperationAllowed(accountId, "ORDER_CONFIRM")) {
                String failReason = "账号当前处于风控状态，跳过免拼调用";
                log.warn("【账号{}】{}: orderId={}", accountId, failReason, orderId);
                if (targetRecordId != null) {
                    orderMapper.updateBargainStage(targetRecordId, 1, "free_shipping_failed", failReason);
                }
                return;
            }

            log.info("【账号{}】开始执行拼一刀免拼（仅免拼不发卡）: orderId={}, xyGoodsId={}, buyerId={}",
                    accountId, orderId, xyGoodsId, buyerId);
            OrderService.FreeShippingResult result = orderService.freeShippingBargainOrder(accountId, orderId, xyGoodsId, buyerId);
            if (result != null && result.isSuccess()) {
                log.info("【账号{}】✅ 拼一刀免拼成功，等待「我已成功小刀，待发货」消息后发卡: orderId={}", accountId, orderId);
                if (targetRecordId != null) {
                    orderMapper.updateBargainStage(targetRecordId, 1, "free_shipping_succeeded", null);
                }
            } else {
                String failReason = result != null && result.getErrorMessage() != null
                        ? "拼一刀免拼失败: " + result.getErrorMessage()
                        : "拼一刀免拼失败";
                log.error("【账号{}】❌ {}: orderId={}", accountId, failReason, orderId);
                if (targetRecordId != null) {
                    orderMapper.updateBargainStage(targetRecordId, 1, "free_shipping_failed", failReason);
                }
                emailNotifyService.sendAutoDeliveryFailEmail(null, xyGoodsId, orderId, failReason);
            }
        } catch (Exception e) {
            log.error("【账号{}】执行拼一刀免拼异常: orderId={}, xyGoodsId={}", accountId, orderId, xyGoodsId, e);
            if (recordId != null) {
                orderMapper.updateBargainStage(recordId, 1, "free_shipping_failed", "免拼异常: " + e.getMessage());
            }
        }
    }

    @Override
    public com.feijimiao.xianyuassistant.common.ResultObject<String> manualDelivery(Long xianyuAccountId, String orderId, String content) {
        try {
            if (orderId == null || orderId.isEmpty()) {
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("订单ID不能为空");
            }
            if (content == null || content.trim().isEmpty()) {
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("发货内容不能为空");
            }

            XianyuGoodsOrder record = orderMapper.selectByAccountIdAndOrderId(xianyuAccountId, orderId);
            if (record == null) {
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("订单记录不存在");
            }

            try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(xianyuAccountId, orderId)) {
            XianyuGoodsOrder latest = orderMapper.selectByAccountIdAndOrderId(xianyuAccountId, orderId);
            if (latest != null && Integer.valueOf(1).equals(latest.getState())) {
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("该订单已完成发货");
            }
            if (reconciliationService.hasUncertainWsSend(xianyuAccountId, orderId)) {
                return com.feijimiao.xianyuassistant.common.ResultObject.failed("该订单发货结果待人工核对");
            }

            String sId = record.getSid() != null && !record.getSid().isBlank()
                    ? record.getSid()
                    : (record.getBuyerUserId() != null ? record.getBuyerUserId() + "@goofish" : orderId);
            String cid = normalizeGoofishId(sId);
            String toId = resolveBuyerToId(latest != null ? latest : record, cid);

            accountMtopPacer.acquireSlotAndWait(String.valueOf(xianyuAccountId), AccountMtopPacer.PacingTier.WS_SEND);
            WsSendStatus sendStatus = webSocketService.sendMessageAwaitAck(xianyuAccountId, cid, toId, content);
            boolean success = sendStatus == WsSendStatus.ACK_OK;
            String timeoutReason = "手工发货 ACK 超时，需人工核对是否已送达";
            if (sendStatus == WsSendStatus.ACK_TIMEOUT) {
                reconciliationService.recordUncertainWsSend(xianyuAccountId, orderId, timeoutReason);
            }
            if (success) {
                updateRecordState(record.getId(), 1, content, null);
                sentMessageSaveService.saveAiAssistantReply(xianyuAccountId, cid, toId, content, record.getXyGoodsId());
                log.info("【账号{}】自定义发货成功: orderId={}", xianyuAccountId, orderId);
                return com.feijimiao.xianyuassistant.common.ResultObject.success("自定义发货成功");
            } else {
                updateRecordState(record.getId(), -1, null, sendStatus == WsSendStatus.ACK_TIMEOUT
                        ? timeoutReason : "消息发送失败");
                log.error("【账号{}】自定义发货失败: orderId={}", xianyuAccountId, orderId);
                return com.feijimiao.xianyuassistant.common.ResultObject.failed(sendStatus == WsSendStatus.ACK_TIMEOUT
                        ? "发货结果不确定，请人工核对" : "消息发送失败");
            }
            }
        } catch (Exception e) {
            log.error("【账号{}】自定义发货异常: orderId={}", xianyuAccountId, orderId, e);
            return com.feijimiao.xianyuassistant.common.ResultObject.failed("自定义发货异常: " + e.getMessage());
        }
    }
}
