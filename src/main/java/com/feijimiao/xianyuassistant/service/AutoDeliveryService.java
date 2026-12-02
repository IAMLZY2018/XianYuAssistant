package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.controller.dto.TriggerAutoDeliveryReqDTO;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;

/**
 * 自动发货服务接口
 */
public interface AutoDeliveryService {
    
    /**
     * 获取商品配置
     */
    XianyuGoodsConfig getGoodsConfig(Long accountId, String xyGoodsId);
    
    /**
     * 获取自动发货配置
     */
    XianyuGoodsAutoDeliveryConfig getAutoDeliveryConfig(Long accountId, String xyGoodsId);
    
    /**
     * 保存或更新商品配置
     */
    void saveOrUpdateGoodsConfig(XianyuGoodsConfig config);
    
    /**
     * 保存或更新自动发货配置
     */
    void saveOrUpdateAutoDeliveryConfig(XianyuGoodsAutoDeliveryConfig config);
    
    /**
     * 记录自动发货
     */
    void recordAutoDelivery(Long accountId, String xyGoodsId, String buyerUserId, String buyerUserName, String content, Integer state);
    
    /**
     * 处理自动发货
     * 当收到"[我已拍下，待付款]"消息时调用
     */
    void handleAutoDelivery(Long accountId, String xyGoodsId, String sId, String buyerUserId, String buyerUserName);
    
    /**
     * 处理自动回复
     * 当收到买家消息时调用
     */
    void handleAutoReply(Long accountId, String xyGoodsId, String sId, String buyerMessage);
    
    /**
     * 获取自动发货记录（分页）
     */
    com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordRespDTO getAutoDeliveryRecords(
            com.feijimiao.xianyuassistant.controller.dto.AutoDeliveryRecordReqDTO reqDTO);

    /**
     * 手动触发发货
     *
     * @param reqDTO 触发发货请求DTO
     * @return 操作结果
     */
    ResultObject<String> triggerAutoDelivery(TriggerAutoDeliveryReqDTO reqDTO);

    /**
     * 执行自动发货核心流程（供事件监听器和手动触发共用）
     *
     * @param recordId 发货记录ID
     * @param accountId 账号ID
     * @param xyGoodsId 商品ID
     * @param sId 会话ID（带@goofish后缀）
     * @param orderId 订单ID
     * @param buyerUserName 买家用户名
     * @param needHumanLikeDelay 是否模拟人工延迟
     */
    void executeDelivery(Long recordId, Long accountId, String xyGoodsId, String sId, String orderId, String buyerUserName, boolean needHumanLikeDelay);

    /**
     * 更新自动确认发货开关
     */
    void updateAutoConfirmShipment(Long accountId, String xyGoodsId, Integer autoConfirmShipment);

    /**
     * 更新拼一刀自动免拼开关
     */
    void updateAutoBargainFreeShipping(Long accountId, String xyGoodsId, Integer autoBargainFreeShipping);

    /**
     * 执行拼一刀「待刀成」阶段免拼动作（只调用一次免拼接口，绝不发卡也不调普通确认发货）
     *
     * @param recordId  订单记录ID
     * @param accountId 账号ID
     * @param xyGoodsId 闲鱼商品ID
     * @param orderId   订单ID
     * @param buyerId   买家ID
     */
    void executeBargainFreeShipping(Long recordId, Long accountId, String xyGoodsId, String orderId, String buyerId);

    /**
     * 手动自定义发货（卖家手动输入内容发送）
     */
    ResultObject<String> manualDelivery(Long xianyuAccountId, String orderId, String content);
}
