package com.feijimiao.xianyuassistant.controller.dto;

import lombok.Data;

@Data
public class StartupStatusDTO {
    private String status;
    private Integer total;
    private Integer processed;
    private Integer connectedCount;
    private String message;
}
