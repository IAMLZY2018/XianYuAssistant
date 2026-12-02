package com.feijimiao.xianyuassistant.event.chatMessageEvent.lister;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsOrder;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageData;
import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageReceivedEvent;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsInfoMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.service.AutoDeliveryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * 自动发货事件监听器
 *
 * <p>监听 {@link ChatMessageReceivedEvent} 事件，支持常规付款发货与拼一刀/二人小刀两阶段流程：</p>
 * <ul>
 *   <li>常规付款：contentType = 26 且 msgContent 包含 "[已付款，待发货]" / "[我已付款，等待你发货]" / "[记得及时发货]"</li>
 *   <li>拼一刀阶段 1（待刀成）：系统卡片 cardTitle = "我已小刀，待刀成" → 仅在开启拼一刀自动免拼时调用一次免拼接口，绝不发卡也不确认发货</li>
 *   <li>拼一刀阶段 2（成功小刀，待发货）：系统卡片 cardTitle = "我已成功小刀，待发货" → 进入正常发卡/文本与确认发货流程</li>
 * </ul>
 */
@Slf4j
@Component
public class ChatMessageEventAutoDeliveryListener {

    @Autowired
    private XianyuGoodsOrderMapper orderMapper;

    @Autowired
    private XianyuGoodsInfoMapper goodsInfoMapper;

    @Autowired
    private XianyuGoodsConfigMapper goodsConfigMapper;

    @Autowired
    private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;

    @Autowired
    private AutoDeliveryService autoDeliveryService;

    @Async
    @EventListener
    public void handleChatMessageReceived(ChatMessageReceivedEvent event) {
        ChatMessageData message = event.getMessageData();
        Long accountId = message.getXianyuAccountId();

        log.info("【账号{}】[AutoDeliveryListener]收到事件: pnmId={}, contentType={}, cardTitle={}, system={}, role={}, xyGoodsId={}, sId={}, orderId={}",
                accountId, message.getPnmId(), message.getContentType(), message.getCardTitle(),
                message.getSystemMessage(), message.getOrderRole(),
                message.getXyGoodsId(), message.getSId(), message.getOrderId());

        try {
            if ("buyer".equalsIgnoreCase(message.getOrderRole())) {
                log.info("【账号{}】检测到买家角色交易卡片，跳过卖家自动发货/免拼: orderId={}", accountId, message.getOrderId());
                return;
            }

            if (isBargainPendingMessage(message)) {
                handleBargainPending(accountId, message);
                return;
            }

            boolean bargainReady = isBargainReadyMessage(message);
            if (!bargainReady && !isPaymentMessage(message)) {
                return;
            }

            if (message.getXyGoodsId() == null || message.getSId() == null) {
                log.warn("【账号{}】消息缺少商品ID或会话ID，无法触发自动发货: pnmId={}", accountId, message.getPnmId());
                return;
            }

            String buyerUserName = message.getSenderUserName();
            log.info("【账号{}】检测到{}消息: xyGoodsId={}, buyerUserId={}, orderId={}",
                    accountId, bargainReady ? "成功小刀待发货" : "已付款待发货",
                    message.getXyGoodsId(), message.getSenderUserId(), message.getOrderId());

            Long xianyuGoodsId = resolveXianyuGoodsId(accountId, message.getXyGoodsId());
            if (xianyuGoodsId == null) {
                return;
            }

            XianyuGoodsConfig goodsConfig = goodsConfigMapper.selectByAccountAndGoodsId(accountId, message.getXyGoodsId());
            if (goodsConfig == null || goodsConfig.getXianyuAutoDeliveryOn() == null || goodsConfig.getXianyuAutoDeliveryOn() != 1) {
                log.info("【账号{}】商品未开启自动发货，跳过: xyGoodsId={}", accountId, message.getXyGoodsId());
                return;
            }

            Long recordId = bargainReady
                    ? findOrCreateBargainReadyOrderRecord(accountId, xianyuGoodsId, message)
                    : createOrderRecord(accountId, xianyuGoodsId, message, false, null);
            if (recordId == null) {
                return;
            }

            autoDeliveryService.executeDelivery(
                    recordId, accountId, message.getXyGoodsId(), message.getSId(),
                    message.getOrderId(), buyerUserName, true);

        } catch (Exception e) {
            log.error("【账号{}】处理自动发货异常: pnmId={}", accountId, message.getPnmId(), e);
        }
    }

    /**
     * 处理拼一刀阶段 1（我已小刀，待刀成）：
     * 1. 记录订单为拼一刀待刀成阶段，防止兜底轮询在未刀成前误调用普通发货
     * 2. 仅当开启「拼一刀自动免拼」时调用免拼接口，且绝不在本阶段发卡密或确认发货
     */
    private void handleBargainPending(Long accountId, ChatMessageData message) {
        if (message.getXyGoodsId() == null || message.getOrderId() == null || message.getOrderId().isBlank()) {
            log.warn("【账号{}】拼一刀待刀成消息缺少商品ID或订单ID，跳过: pnmId={}, xyGoodsId={}, orderId={}",
                    accountId, message.getPnmId(), message.getXyGoodsId(), message.getOrderId());
            return;
        }

        Long xianyuGoodsId = resolveXianyuGoodsId(accountId, message.getXyGoodsId());
        if (xianyuGoodsId == null) {
            return;
        }

        Long recordId = findOrCreateBargainPendingOrderRecord(accountId, xianyuGoodsId, message);

        XianyuGoodsAutoDeliveryConfig baseConfig = autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, message.getXyGoodsId());
        boolean autoBargain = baseConfig != null
                && baseConfig.getAutoBargainFreeShipping() != null
                && baseConfig.getAutoBargainFreeShipping() == 1;
        if (!autoBargain) {
            log.info("【账号{}】商品未开启拼一刀自动免拼，仅记录待刀成状态等待买家刀成: xyGoodsId={}, orderId={}",
                    accountId, message.getXyGoodsId(), message.getOrderId());
            return;
        }

        autoDeliveryService.executeBargainFreeShipping(
                recordId, accountId, message.getXyGoodsId(), message.getOrderId(), message.getSenderUserId());
    }

    boolean isBargainPendingMessage(ChatMessageData message) {
        if (!Boolean.TRUE.equals(message.getSystemMessage())) {
            return false;
        }
        String title = message.getCardTitle();
        return "我已小刀，待刀成".equals(title) || "我已小刀,待刀成".equals(title);
    }

    boolean isBargainReadyMessage(ChatMessageData message) {
        if (!Boolean.TRUE.equals(message.getSystemMessage())) {
            return false;
        }
        String title = message.getCardTitle();
        return "我已成功小刀，待发货".equals(title) || "我已成功小刀,待发货".equals(title);
    }

    boolean isPaymentMessage(ChatMessageData message) {
        if (message.getContentType() == null || message.getContentType() != 26) {
            return false;
        }
        if (message.getMsgContent() == null) {
            return false;
        }
        return message.getMsgContent().contains("[已付款，待发货]")
                || message.getMsgContent().contains("[我已付款，等待你发货]")
                || message.getMsgContent().contains("[记得及时发货]");
    }

    private Long resolveXianyuGoodsId(Long accountId, String xyGoodsId) {
        QueryWrapper<XianyuGoodsInfo> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("xy_good_id", xyGoodsId);
        queryWrapper.eq("xianyu_account_id", accountId);
        XianyuGoodsInfo goodsInfo = goodsInfoMapper.selectOne(queryWrapper);
        if (goodsInfo == null) {
            log.warn("【账号{}】未找到商品信息: xyGoodsId={}", accountId, xyGoodsId);
            return null;
        }
        return goodsInfo.getId();
    }

    private Long findOrCreateBargainPendingOrderRecord(Long accountId, Long xianyuGoodsId, ChatMessageData message) {
        XianyuGoodsOrder existing = orderMapper.selectByAccountIdAndOrderId(accountId, message.getOrderId());
        if (existing != null) {
            if (!Integer.valueOf(1).equals(existing.getIsBargain())) {
                orderMapper.updateBargainStage(existing.getId(), 1,
                        existing.getBargainStage() != null ? existing.getBargainStage() : "pending",
                        existing.getFailReason());
            }
            return existing.getId();
        }
        return createOrderRecord(accountId, xianyuGoodsId, message, true, "pending");
    }

    private Long findOrCreateBargainReadyOrderRecord(Long accountId, Long xianyuGoodsId, ChatMessageData message) {
        if (message.getOrderId() != null && !message.getOrderId().isBlank()) {
            XianyuGoodsOrder existing = orderMapper.selectByAccountIdAndOrderId(accountId, message.getOrderId());
            if (existing != null) {
                orderMapper.markBargainReady(existing.getId(), message.getSId(),
                        message.getSenderUserId(), message.getSenderUserName(), "ready");
                return existing.getId();
            }
        }
        return createOrderRecord(accountId, xianyuGoodsId, message, true, "ready");
    }

    private Long createOrderRecord(Long accountId, Long xianyuGoodsId, ChatMessageData message,
                                   boolean isBargain, String bargainStage) {
        XianyuGoodsOrder record = new XianyuGoodsOrder();
        record.setXianyuAccountId(accountId);
        record.setXianyuGoodsId(xianyuGoodsId);
        record.setXyGoodsId(message.getXyGoodsId());
        record.setPnmId(message.getPnmId());
        record.setBuyerUserId(message.getSenderUserId());
        record.setBuyerUserName(message.getSenderUserName());
        record.setSid(message.getSId());
        record.setOrderId(message.getOrderId());
        record.setContent(null);
        record.setState(0);
        record.setConfirmState(0);
        record.setIsBargain(isBargain ? 1 : 0);
        record.setBargainStage(bargainStage);

        try {
            int result = orderMapper.insert(record);
            if (result > 0) {
                log.info("【账号{}】✅ 创建订单记录成功: recordId={}, orderId={}, isBargain={}, stage={}",
                        accountId, record.getId(), message.getOrderId(), isBargain, bargainStage);
                return record.getId();
            } else {
                log.error("【账号{}】❌ 创建订单记录失败: pnmId={}, orderId={}", accountId, message.getPnmId(), message.getOrderId());
                return null;
            }
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().contains("UNIQUE constraint failed")) {
                log.info("【账号{}】消息已处理过，跳过: pnmId={}, xyGoodsId={}", accountId, message.getPnmId(), message.getXyGoodsId());
                return null;
            }
            throw new RuntimeException("创建订单记录失败", e);
        }
    }
}
