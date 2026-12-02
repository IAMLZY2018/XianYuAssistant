package com.feijimiao.xianyuassistant.entity;

import lombok.Data;

@Data
public class XianyuOrderReconciliation {
    private Long id;
    private Long xianyuAccountId;
    private String orderId;
    private String kind;
    private String status;
    private Integer attemptCount;
    private String lastError;
    private String resolveNote;
    private String createdTime;
    private String updatedTime;
}
