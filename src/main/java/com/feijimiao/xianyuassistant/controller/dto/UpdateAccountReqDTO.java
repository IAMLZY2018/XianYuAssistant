package com.feijimiao.xianyuassistant.controller.dto;

import lombok.Data;

/**
 * 更新账号请求DTO
 */
@Data
public class UpdateAccountReqDTO {
    private Long accountId;       // 账号ID
    private String accountNote;   // 账号备注
    private Integer autoConnect;  // 服务重启后自动连接，0或1
}
