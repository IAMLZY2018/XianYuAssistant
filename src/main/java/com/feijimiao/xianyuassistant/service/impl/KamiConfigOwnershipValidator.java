package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.entity.XianyuKamiConfig;
import com.feijimiao.xianyuassistant.exception.BusinessException;
import com.feijimiao.xianyuassistant.mapper.XianyuKamiConfigMapper;

final class KamiConfigOwnershipValidator {

    private KamiConfigOwnershipValidator() {
    }

    static void validate(Long accountId, Integer deliveryMode, String kamiConfigIds,
                         XianyuKamiConfigMapper configMapper) {
        if (!Integer.valueOf(2).equals(deliveryMode) || kamiConfigIds == null || kamiConfigIds.isBlank()) {
            return;
        }
        if (accountId == null || accountId <= 0) {
            throw new BusinessException("闲鱼账号ID不能为空");
        }
        for (String value : kamiConfigIds.split(",")) {
            String trimmed = value.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            final Long configId;
            try {
                configId = Long.valueOf(trimmed);
            } catch (NumberFormatException e) {
                throw new BusinessException("卡密配置ID格式无效");
            }
            XianyuKamiConfig config = configMapper.selectById(configId);
            if (config == null || !accountId.equals(config.getXianyuAccountId())) {
                throw new BusinessException("绑定的卡密配置不存在或不属于当前账号");
            }
        }
    }
}
