package com.feijimiao.xianyuassistant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("xianyu_account_risk_state")
public class XianyuAccountRiskState {
    @TableId(value = "xianyu_account_id", type = IdType.INPUT)
    private Long xianyuAccountId;
    private String riskLevel;
    private String riskCode;
    private String riskReason;
    private String captchaUrl;
    private String cooldownUntil;
    private String sessionCooldownUntil;
    private Integer consecutiveFailCount;
    private Integer dailyRequestCount;
    private String dailyRequestDate;
    private String lastNoticeTime;
    private String updatedTime;
}
