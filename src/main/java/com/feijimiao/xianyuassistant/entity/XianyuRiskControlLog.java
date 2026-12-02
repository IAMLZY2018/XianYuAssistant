package com.feijimiao.xianyuassistant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("xianyu_risk_control_log")
public class XianyuRiskControlLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long xianyuAccountId;
    private String eventType;
    private String operation;
    private String riskCode;
    private String reason;
    private String createdTime;
}
