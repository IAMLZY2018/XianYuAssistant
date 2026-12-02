package com.feijimiao.xianyuassistant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.feijimiao.xianyuassistant.entity.XianyuRiskControlLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface XianyuRiskControlLogMapper extends BaseMapper<XianyuRiskControlLog> {
    @Select("<script>SELECT * FROM xianyu_risk_control_log <where>" +
            "<if test='accountId != null'>xianyu_account_id = #{accountId}</if>" +
            "</where> ORDER BY id DESC LIMIT #{limit}</script>")
    List<XianyuRiskControlLog> selectRecent(@Param("accountId") Long accountId, @Param("limit") int limit);

    @Select("SELECT event_type AS eventType, COUNT(*) AS count FROM xianyu_risk_control_log WHERE date(created_time)=date('now','localtime') GROUP BY event_type")
    List<Map<String, Object>> selectTodayStats();

    @Insert("INSERT INTO xianyu_risk_control_log (xianyu_account_id, event_type, operation, risk_code, reason) VALUES (#{log.xianyuAccountId}, #{log.eventType}, #{log.operation}, #{log.riskCode}, #{log.reason})")
    int insertLog(@Param("log") XianyuRiskControlLog log);
}
