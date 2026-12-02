package com.feijimiao.xianyuassistant.controller;

import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/account/risk")
public class AccountRiskController {

    @Autowired
    private AccountRiskGuardService riskGuardService;
    @Autowired
    private XianyuAccountMapper accountMapper;

    @GetMapping("/status")
    public ResultObject<Map<String, Object>> status(@RequestParam Long accountId) {
        if (accountId == null || accountId <= 0 || accountMapper.selectById(accountId) == null) {
            return ResultObject.failed("账号不存在");
        }
        return ResultObject.success(riskGuardService.getRiskStatus(accountId));
    }

    @GetMapping("/logs")
    public ResultObject<Map<String, Object>> logs(@RequestParam(required = false) Long accountId,
                                                   @RequestParam(defaultValue = "50") Integer limit) {
        if (accountId != null && (accountId <= 0 || accountMapper.selectById(accountId) == null)) {
            return ResultObject.failed("账号不存在");
        }
        int safeLimit = limit == null ? 50 : Math.max(1, Math.min(200, limit));
        return ResultObject.success(riskGuardService.getRiskLogs(accountId, safeLimit));
    }

    @PostMapping("/clear")
    public ResultObject<Boolean> clear(@RequestBody Map<String, Object> body) {
        Long accountId = parseAccountId(body == null ? null : body.get("accountId"));
        String note = body == null || body.get("note") == null ? "" : String.valueOf(body.get("note")).trim();
        if (accountId == null || accountId <= 0) {
            return ResultObject.validateFailed("accountId必须大于0");
        }
        if (note.length() > 200) {
            return ResultObject.validateFailed("note长度不能超过200");
        }
        if (accountMapper.selectById(accountId) == null) {
            return ResultObject.failed("账号不存在");
        }
        return ResultObject.success(riskGuardService.clearRiskStateManually(accountId, note));
    }

    private Long parseAccountId(Object rawId) {
        if (rawId instanceof Number number) {
            return number.longValue();
        }
        if (rawId instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
