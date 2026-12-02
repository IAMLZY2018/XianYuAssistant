package com.feijimiao.xianyuassistant.controller.dto;

import lombok.Data;

/** 二维码登录请求；targetAccountId 为空表示新增账号。 */
@Data
public class QRLoginGenerateReqDTO {
    private Long targetAccountId;
}
