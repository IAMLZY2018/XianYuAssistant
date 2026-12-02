package com.feijimiao.xianyuassistant.controller.dto;

import lombok.Data;

@Data
public class BatchWebSocketStatusDTO {
    private Long xianyuAccountId;
    private String accountNote;
    private String unb;
    private Integer accountStatus;
    private Integer autoConnect;
    private Boolean connected;
    private Integer cookieStatus;
    private Boolean hasWebsocketToken;
    private Long tokenExpireTime;
    private String riskLevel;
    private String riskReason;
    private Boolean autoDeliveryOn;
    private Boolean autoReplyOn;
}
