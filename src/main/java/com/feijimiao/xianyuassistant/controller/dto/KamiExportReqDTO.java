package com.feijimiao.xianyuassistant.controller.dto;

import lombok.Data;

@Data
public class KamiExportReqDTO {
    private Long xianyuAccountId;
    private Long kamiConfigId;
    private Boolean includeUnused;
    private Boolean includeUsed;
}
