package com.feijimiao.xianyuassistant.entity;

import lombok.Data;

/**
 * 商品订单实体类
 */
@Data
public class XianyuGoodsOrder {
    
    private Long id;
    
    private Long xianyuAccountId;
    
    private Long xianyuGoodsId;
    
    private String xyGoodsId;
    
    private String pnmId;
    
    private String orderId;
    
    private String buyerUserId;
    
    private String buyerUserName;
    
    private String sid;
    
    private String content;
    
    private Integer state;
    
    private String failReason;
    
    private Integer confirmState;
    
    private String createTime;
    
    private String goodsTitle;

    private String skuName;

    private String orderCreateTime;

    private String paySuccessTime;

    private String consignTime;

    private String totalPrice;

    private Integer buyNum;

    /**
     * 是否拼一刀/小刀订单：0-否，1-是
     */
    private Integer isBargain;

    /**
     * 拼一刀阶段状态：pending / free_shipping_running / free_shipping_succeeded / free_shipping_failed / ready
     */
    private String bargainStage;
}
