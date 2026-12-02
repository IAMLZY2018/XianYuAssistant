package com.feijimiao.xianyuassistant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuCookie;
import com.feijimiao.xianyuassistant.entity.XianyuChatMessage;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo;
import com.feijimiao.xianyuassistant.entity.XianyuKamiConfig;
import com.feijimiao.xianyuassistant.entity.XianyuKeywordReplyRule;
import com.feijimiao.xianyuassistant.entity.XianyuKamiItem;
import com.feijimiao.xianyuassistant.entity.XianyuKamiUsageRecord;
import com.feijimiao.xianyuassistant.entity.XianyuKeywordReplyContent;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsSku;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsSkuProperty;
import com.feijimiao.xianyuassistant.entity.XianyuRiskControlLog;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuChatMessageMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsInfoMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoDeliveryConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsOrderMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoReplyRecordMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuOperationLogMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKamiConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKamiItemMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKamiUsageRecordMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKeywordReplyRuleMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKeywordReplyContentMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsSkuMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsSkuPropertyMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuHumanInterventionRecordMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuRiskControlLogMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountRiskStateMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuOrderReconciliationMapper;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.exception.BusinessException;
import com.feijimiao.xianyuassistant.service.WebSocketTokenService;
import com.feijimiao.xianyuassistant.utils.AccountDisplayNameUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * 账号服务实现类
 */
@Slf4j
@Service
public class AccountServiceImpl implements AccountService {

    @Autowired
    private XianyuAccountMapper accountMapper;

    @Autowired
    private XianyuCookieMapper cookieMapper;
    
    @Autowired
    private XianyuChatMessageMapper chatMessageMapper;
    
    @Autowired
    private XianyuGoodsInfoMapper goodsInfoMapper;
    
    @Autowired
    private XianyuGoodsConfigMapper goodsConfigMapper;
    
    @Autowired
    private XianyuGoodsAutoDeliveryConfigMapper autoDeliveryConfigMapper;
    
    @Autowired
    private com.feijimiao.xianyuassistant.service.EmailNotifyService emailNotifyService;
    
    @Autowired
    private XianyuGoodsOrderMapper orderMapper;
    
    @Autowired
    private XianyuGoodsAutoReplyRecordMapper autoReplyRecordMapper;
    
    @Autowired
    private XianyuOperationLogMapper operationLogMapper;

    @Autowired
    @Lazy
    private com.feijimiao.xianyuassistant.service.AccountRiskGuardService riskGuardService;

    @Autowired
    @Lazy
    private WebSocketTokenService webSocketTokenService;

    @Autowired
    private AccountDisplayNameUtils accountDisplayNameUtils;

    @Autowired
    private XianyuKamiConfigMapper kamiConfigMapper;
    @Autowired
    private XianyuKamiItemMapper kamiItemMapper;
    @Autowired
    private XianyuKamiUsageRecordMapper kamiUsageRecordMapper;
    @Autowired
    private XianyuKeywordReplyRuleMapper keywordReplyRuleMapper;
    @Autowired
    private XianyuKeywordReplyContentMapper keywordReplyContentMapper;
    @Autowired
    private XianyuGoodsSkuMapper goodsSkuMapper;
    @Autowired
    private XianyuGoodsSkuPropertyMapper goodsSkuPropertyMapper;
    @Autowired
    private XianyuHumanInterventionRecordMapper humanInterventionRecordMapper;
    @Autowired
    private XianyuRiskControlLogMapper riskControlLogMapper;
    @Autowired
    private XianyuAccountRiskStateMapper accountRiskStateMapper;
    @Autowired
    private XianyuOrderReconciliationMapper orderReconciliationMapper;

    @Autowired
    @Lazy
    private com.feijimiao.xianyuassistant.service.WebSocketService webSocketService;
    @Autowired
    private com.feijimiao.xianyuassistant.config.PlaywrightManager playwrightManager;
    @Autowired
    private PlatformTransactionManager transactionManager;
    
    private static final DateTimeFormatter DATETIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    
    /**
     * 获取当前时间字符串
     */
    private String getCurrentTimeString() {
        return LocalDateTime.now().format(DATETIME_FORMATTER);
    }
    
    /**
     * 获取未来时间字符串
     */
    private String getFutureTimeString(int days) {
        return LocalDateTime.now().plusDays(days).format(DATETIME_FORMATTER);
    }
    
    /**
     * 从Cookie字符串中提取_m_h5_tk值
     *
     * @param cookie Cookie字符串
     * @return _m_h5_tk值，如果未找到则返回null
     */
    private java.util.Map<String, String> parseCookieText(String cookieText) {
        java.util.Map<String, String> values = new java.util.HashMap<>();
        if (cookieText == null || cookieText.isBlank()) {
            return values;
        }
        for (String part : cookieText.split(";\\s*")) {
            int separator = part.indexOf('=');
            if (separator > 0) {
                values.put(part.substring(0, separator).trim(), part.substring(separator + 1).trim());
            }
        }
        return values;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long saveAccountAndCookie(String accountNote, String unb, String cookieText) {
        return saveAccountAndCookie(accountNote, unb, cookieText, null);
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long saveAccountAndCookie(String accountNote, String unb, String cookieText, String mH5Tk) {
        try {
            if (cookieText == null || cookieText.isBlank()) {
                throw new BusinessException("Cookie不能为空");
            }
            java.util.Map<String, String> parsedCookies = parseCookieText(cookieText);
            String cookieUnb = parsedCookies.get("unb");
            if (unb == null || unb.isBlank()) {
                unb = cookieUnb;
            }
            if (unb == null || unb.isBlank()) {
                throw new BusinessException("无法从Cookie中提取UNB");
            }
            if (cookieUnb != null && !cookieUnb.isBlank() && !unb.equals(cookieUnb)) {
                throw new BusinessException("UNB与Cookie不一致");
            }
            if (accountNote != null && accountNote.length() > 100) {
                throw new BusinessException("账号备注不能超过100个字符");
            }
            if (mH5Tk == null || mH5Tk.isBlank()) {
                mH5Tk = parsedCookies.get("_m_h5_tk");
            }

            // 1. 检查账号是否已存在（根据UNB）
            LambdaQueryWrapper<XianyuAccount> accountQuery = new LambdaQueryWrapper<>();
            accountQuery.eq(XianyuAccount::getUnb, unb).last("LIMIT 2");
            java.util.List<XianyuAccount> matchingAccounts = accountMapper.selectList(accountQuery);
            if (matchingAccounts.size() > 1) {
                log.warn("发现重复UNB账号记录，拒绝自动选择或覆盖: 命中数量至少为2");
                throw new BusinessException("发现重复UNB账号记录，请先人工核查后再更新Cookie");
            }
            XianyuAccount existingAccount = matchingAccounts.isEmpty() ? null : matchingAccounts.get(0);

            Long accountId;
            if (existingAccount != null) {
                // 默认扫码备注不覆盖用户自行设置的名称。
                accountId = existingAccount.getId();
                String generatedNote = "账号_" + unb.substring(0, Math.min(8, unb.length()));
                if (existingAccount.getAccountNote() == null || existingAccount.getAccountNote().isBlank()
                        || (accountNote != null && !accountNote.isBlank()
                        && !accountNote.equals(generatedNote))) {
                    existingAccount.setAccountNote(accountNote);
                }
                existingAccount.setStatus(1); // 正常状态
                existingAccount.setUpdatedTime(getCurrentTimeString());
                accountMapper.updateById(existingAccount);
                accountNote = existingAccount.getAccountNote();
            } else {
                // 创建新账号
                XianyuAccount account = new XianyuAccount();
                account.setAccountNote(accountNote);
                account.setUnb(unb);
                account.setStatus(1);
                account.setCreatedTime(getCurrentTimeString());
                account.setUpdatedTime(getCurrentTimeString());
                accountMapper.insert(account);
                accountId = account.getId();
                log.info("创建新账号成功: accountId={}", accountId);
                accountNote = account.getAccountNote();
            }

            accountDisplayNameUtils.updateCache(accountId, accountNote);

            // 2. 保存或更新Cookie
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, accountId)
                    .orderByDesc(XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            XianyuCookie existingCookie = cookieMapper.selectOne(cookieQuery);

            if (existingCookie != null) {
                // Cookie已存在，更新
                cookieMapper.update(null, new LambdaUpdateWrapper<XianyuCookie>()
                        .eq(XianyuCookie::getId, existingCookie.getId())
                        .set(XianyuCookie::getCookieText, cookieText)
                        .set(XianyuCookie::getMH5Tk, mH5Tk)
                        .set(XianyuCookie::getCookieStatus, 1)
                        .set(XianyuCookie::getWebsocketToken, null)
                        .set(XianyuCookie::getTokenExpireTime, 0L)
                        .set(XianyuCookie::getExpireTime, getFutureTimeString(30))
                        .set(XianyuCookie::getUpdatedTime, getCurrentTimeString()));
                log.info("更新Cookie成功: cookieId={}, m_h5_tk={}", 
                        existingCookie.getId(), mH5Tk != null ? "已保存" : "未提供");
            } else {
                // 创建新Cookie
                XianyuCookie cookie = new XianyuCookie();
                cookie.setXianyuAccountId(accountId);
                cookie.setCookieText(cookieText);
                cookie.setMH5Tk(mH5Tk);
                cookie.setCookieStatus(1);
                cookie.setWebsocketToken(null);
                cookie.setTokenExpireTime(0L);
                cookie.setExpireTime(getFutureTimeString(30));
                cookie.setCreatedTime(getCurrentTimeString());
                cookie.setUpdatedTime(getCurrentTimeString());
                cookieMapper.insert(cookie);
                log.info("创建新Cookie成功: cookieId={}, m_h5_tk={}", 
                        cookie.getId(), mH5Tk != null ? "已保存" : "未提供");
            }

            webSocketTokenService.clearCaptchaWait(accountId);
            if (mH5Tk != null && !mH5Tk.isBlank()) {
                riskGuardService.clearRiskStateManually(accountId, "更新有效Cookie");
            }

            log.info("保存账号和Cookie完成: accountId={}", accountId);
            return accountId;

        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("保存账号和Cookie失败", e);
            throw new BusinessException("保存账号和Cookie失败", e);
        }
    }

    @Override
    public String getCookieByAccountId(Long accountId) {
        try {
            log.info("根据账号ID获取Cookie: accountId={}", accountId);

            // 查询最新的有效Cookie
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, accountId)
                    .eq(XianyuCookie::getCookieStatus, 1) // 只查询有效的Cookie
                    .orderByDesc(XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie == null) {
                log.warn("未找到有效Cookie: accountId={}", accountId);
                return null;
            }

            log.info("获取Cookie成功: accountId={}", accountId);
            return cookie.getCookieText();

        } catch (Exception e) {
            log.error("获取Cookie失败: accountId={}", accountId, e);
            return null;
        }
    }

    @Override
    public String getCookieByUnb(String unb) {
        try {
            // 1. 根据UNB查询账号
            LambdaQueryWrapper<XianyuAccount> accountQuery = new LambdaQueryWrapper<>();
            accountQuery.eq(XianyuAccount::getUnb, unb);
            XianyuAccount account = accountMapper.selectOne(accountQuery);

            if (account == null) {
                log.warn("未找到账号: unb={}", unb);
                return null;
            }

            // 2. 查询Cookie
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, account.getId())
                    .eq(XianyuCookie::getCookieStatus, 1) // 只查询有效的Cookie
                    .orderByDesc(XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie == null) {
                log.warn("未找到有效Cookie: accountId={}", account.getId());
                return null;
            }

            log.info("获取Cookie成功: unb={}, accountId={}", unb, account.getId());
            return cookie.getCookieText();

        } catch (Exception e) {
            log.error("获取Cookie失败: unb={}", unb, e);
            return null;
        }
    }

    @Override
    public String getCookieByAccountNote(String accountNote) {
        try {
            // 1. 根据账号备注查询账号
            LambdaQueryWrapper<XianyuAccount> accountQuery = new LambdaQueryWrapper<>();
            accountQuery.eq(XianyuAccount::getAccountNote, accountNote);
            XianyuAccount account = accountMapper.selectOne(accountQuery);

            if (account == null) {
                log.warn("未找到账号: accountNote={}", accountNote);
                return null;
            }

            // 2. 查询Cookie
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, account.getId())
                    .eq(XianyuCookie::getCookieStatus, 1)
                    .orderByDesc(XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie == null) {
                log.warn("未找到有效Cookie: accountId={}", account.getId());
                return null;
            }

            log.info("获取Cookie成功: accountNote={}, accountId={}", accountNote, account.getId());
            return cookie.getCookieText();

        } catch (Exception e) {
            log.error("获取Cookie失败: accountNote={}", accountNote, e);
            return null;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateCookie(Long accountId, String cookieText) {
        try {
            log.info("更新Cookie: accountId={}", accountId);

            // 查询现有Cookie
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, accountId);
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie != null) {
                // 更新现有Cookie
                cookie.setCookieText(cookieText);
                cookie.setCookieStatus(1);
                cookie.setExpireTime(getFutureTimeString(30));
                cookie.setUpdatedTime(getCurrentTimeString());
                cookieMapper.updateById(cookie);
            } else {
                // 创建新Cookie
                cookie = new XianyuCookie();
                cookie.setXianyuAccountId(accountId);
                cookie.setCookieText(cookieText);
                cookie.setCookieStatus(1);
                cookie.setExpireTime(getFutureTimeString(30));
                cookie.setCreatedTime(getCurrentTimeString());
                cookie.setUpdatedTime(getCurrentTimeString());
                cookieMapper.insert(cookie);
            }

            log.info("更新Cookie成功: accountId={}", accountId);
            return true;

        } catch (Exception e) {
            log.error("更新Cookie失败: accountId={}", accountId, e);
            return false;
        }
    }
    
    @Override
    public String getMh5tkByAccountId(Long accountId) {
        try {
            log.info("根据账号ID获取m_h5_tk: accountId={}", accountId);

            // 查询Cookie记录
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, accountId)
                    .eq(XianyuCookie::getCookieStatus, 1)
                    .orderByDesc(XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie == null) {
                log.warn("未找到Cookie记录: accountId={}", accountId);
                return null;
            }

            String mH5Tk = cookie.getMH5Tk();
            if (mH5Tk != null && !mH5Tk.isEmpty()) {
                log.info("获取m_h5_tk成功: accountId={}", accountId);
            } else {
                log.warn("m_h5_tk为空: accountId={}", accountId);
            }
            
            return mH5Tk;

        } catch (Exception e) {
            log.error("获取m_h5_tk失败: accountId={}", accountId, e);
            return null;
        }
    }
    
    @Override
    public Long getAccountIdByAccountNote(String accountNote) {
        try {
            log.info("根据账号备注获取账号ID: accountNote={}", accountNote);

            // 查询账号
            LambdaQueryWrapper<XianyuAccount> accountQuery = new LambdaQueryWrapper<>();
            accountQuery.eq(XianyuAccount::getAccountNote, accountNote);
            XianyuAccount account = accountMapper.selectOne(accountQuery);

            if (account == null) {
                log.warn("未找到账号: accountNote={}", accountNote);
                return null;
            }

            log.info("获取账号ID成功: accountNote={}, accountId={}", accountNote, account.getId());
            return account.getId();

        } catch (Exception e) {
            log.error("获取账号ID失败: accountNote={}", accountNote, e);
            return null;
        }
    }
    
    @Override
    public Long getAccountIdByUnb(String unb) {
        try {
            log.info("根据UNB获取账号ID: unb={}", unb);

            // 查询账号
            LambdaQueryWrapper<XianyuAccount> accountQuery = new LambdaQueryWrapper<>();
            accountQuery.eq(XianyuAccount::getUnb, unb);
            XianyuAccount account = accountMapper.selectOne(accountQuery);

            if (account == null) {
                log.warn("未找到账号: unb={}", unb);
                return null;
            }

            log.info("获取账号ID成功: unb={}, accountId={}", unb, account.getId());
            return account.getId();

        } catch (Exception e) {
            log.error("获取账号ID失败: unb={}", unb, e);
            return null;
        }
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateCookieStatus(Long accountId, Integer cookieStatus) {
        return updateCookieStatus(accountId, cookieStatus, false);
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateCookieStatus(Long accountId, Integer cookieStatus, boolean sendNotify) {
        try {
            log.info("更新Cookie状态: accountId={}, cookieStatus={}, sendNotify={}", accountId, cookieStatus, sendNotify);

            // 查询Cookie记录
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, accountId);
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie == null) {
                log.warn("未找到Cookie记录: accountId={}", accountId);
                return false;
            }

            Integer oldStatus = cookie.getCookieStatus();
            
            // 更新Cookie状态
            cookie.setCookieStatus(cookieStatus);
            cookie.setUpdatedTime(getCurrentTimeString());
            cookieMapper.updateById(cookie);

            log.info("更新Cookie状态成功: accountId={}, cookieStatus={}", accountId, cookieStatus);
            
            // 只有在明确指定发送通知时才发送邮件（即确认无法自动续期后）
            if (sendNotify && Objects.equals(cookieStatus, 2) && !Objects.equals(oldStatus, 2)) {
                try {
                    XianyuAccount account = accountMapper.selectById(accountId);
                    String accountNote = account != null ? account.getAccountNote() : null;
                    log.info("【账号{}】Cookie已确认无法自动续期，触发Cookie过期通知流程", accountId);
                    emailNotifyService.sendCookieExpireNotifyEmail(accountId, accountNote);
                } catch (Exception e) {
                    log.error("【账号{}】发送Cookie过期邮件通知失败", accountId, e);
                }
            } else if (Objects.equals(cookieStatus, 2) && !Objects.equals(oldStatus, 2)) {
                log.info("【账号{}】Cookie被标记为过期，但未指定发送通知（可能系统将尝试自动续期）", accountId);
            }
            
            return true;

        } catch (Exception e) {
            log.error("更新Cookie状态失败: accountId={}, cookieStatus={}", accountId, cookieStatus, e);
            return false;
        }
    }
    
    @Override
    public boolean deleteAccountAndRelatedData(Long accountId) {
        if (accountId == null || accountId <= 0) {
            throw new BusinessException("账号ID无效");
        }
        if (!webSocketService.beginStopping(accountId)) {
            throw new BusinessException("账号正在删除中，请稍候");
        }

        try {
            webSocketService.stopWebSocket(accountId);
            webSocketTokenService.clearCaptchaWait(accountId);

            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            Integer deletedAccountCount = transaction.execute(status -> {
                LambdaQueryWrapper<XianyuKamiConfig> kamiConfigQuery = new LambdaQueryWrapper<>();
                kamiConfigQuery.eq(XianyuKamiConfig::getXianyuAccountId, accountId);
                java.util.List<XianyuKamiConfig> kamiConfigs = kamiConfigMapper.selectList(kamiConfigQuery);
                java.util.List<Long> kamiConfigIds = kamiConfigs.stream()
                        .map(XianyuKamiConfig::getId).filter(java.util.Objects::nonNull).toList();

                // 卡密依赖顺序：使用记录 -> 卡密明细 -> 卡密配置。
                kamiUsageRecordMapper.delete(new LambdaQueryWrapper<XianyuKamiUsageRecord>()
                        .eq(XianyuKamiUsageRecord::getXianyuAccountId, accountId));
                if (!kamiConfigIds.isEmpty()) {
                    kamiItemMapper.delete(new LambdaQueryWrapper<XianyuKamiItem>()
                            .in(XianyuKamiItem::getKamiConfigId, kamiConfigIds));
                }
                kamiConfigMapper.delete(new LambdaQueryWrapper<XianyuKamiConfig>()
                        .eq(XianyuKamiConfig::getXianyuAccountId, accountId));

                // 关键词回复依赖顺序：内容 -> 规则。
                LambdaQueryWrapper<XianyuKeywordReplyRule> keywordRuleQuery = new LambdaQueryWrapper<>();
                keywordRuleQuery.eq(XianyuKeywordReplyRule::getXianyuAccountId, accountId);
                java.util.List<Long> keywordRuleIds = keywordReplyRuleMapper.selectList(keywordRuleQuery).stream()
                        .map(XianyuKeywordReplyRule::getId).filter(java.util.Objects::nonNull).toList();
                if (!keywordRuleIds.isEmpty()) {
                    keywordReplyContentMapper.delete(new LambdaQueryWrapper<XianyuKeywordReplyContent>()
                            .in(XianyuKeywordReplyContent::getRuleId, keywordRuleIds));
                }
                keywordReplyRuleMapper.delete(new LambdaQueryWrapper<XianyuKeywordReplyRule>()
                        .eq(XianyuKeywordReplyRule::getXianyuAccountId, accountId));

                // SKU 属性与 SKU 均按账号归属删除。
                goodsSkuPropertyMapper.delete(new LambdaQueryWrapper<XianyuGoodsSkuProperty>()
                        .eq(XianyuGoodsSkuProperty::getXianyuAccountId, accountId));
                goodsSkuMapper.delete(new LambdaQueryWrapper<XianyuGoodsSku>()
                        .eq(XianyuGoodsSku::getXianyuAccountId, accountId));

                humanInterventionRecordMapper.deleteByAccountId(accountId);
                orderReconciliationMapper.deleteByAccountId(accountId);
                riskControlLogMapper.delete(new LambdaQueryWrapper<XianyuRiskControlLog>()
                        .eq(XianyuRiskControlLog::getXianyuAccountId, accountId));
                accountRiskStateMapper.deleteById(accountId);

                // 其余关联表按子表到父表顺序删除。
                chatMessageMapper.deleteByAccountId(accountId);
                autoReplyRecordMapper.deleteByAccountId(accountId);
                orderMapper.deleteByAccountId(accountId);
                autoDeliveryConfigMapper.deleteByAccountId(accountId);
                goodsConfigMapper.deleteByAccountId(accountId);
                goodsInfoMapper.delete(new LambdaQueryWrapper<XianyuGoodsInfo>()
                        .eq(XianyuGoodsInfo::getXianyuAccountId, accountId));
                operationLogMapper.deleteByAccountId(accountId);
                cookieMapper.delete(new LambdaQueryWrapper<XianyuCookie>()
                        .eq(XianyuCookie::getXianyuAccountId, accountId));
                return accountMapper.deleteById(accountId);
            });

            if (deletedAccountCount == null || deletedAccountCount == 0) {
                return false;
            }

            try {
                accountDisplayNameUtils.clearCache(accountId);
            } catch (Exception cleanupError) {
                log.error("账号已删除，但清理显示名称缓存失败: accountId={}", accountId, cleanupError);
            }
            try {
                riskGuardService.evictAccountCache(accountId);
            } catch (Exception cleanupError) {
                log.error("账号已删除，但清理风控缓存失败: accountId={}", accountId, cleanupError);
            }
            try {
                playwrightManager.deleteAccountProfileDirectory(accountId);
            } catch (Exception cleanupError) {
                log.error("账号已删除，但清理浏览器Profile失败: accountId={}", accountId, cleanupError);
            }
            log.info("账号及其全部关联数据删除成功: accountId={}", accountId);
            return true;
        } catch (Exception e) {
            log.error("删除账号及其关联数据失败: accountId={}", accountId, e);
            if (e instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException("删除账号失败", e);
        } finally {
            webSocketService.endStopping(accountId);
        }
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateAccountCookie(Long accountId, String unb, String cookieText) {
        try {
            if (accountId == null || accountId <= 0) {
                throw new BusinessException("账号ID无效");
            }
            if (cookieText == null || cookieText.isBlank()) {
                throw new BusinessException("Cookie不能为空");
            }
            java.util.Map<String, String> parsedCookies = parseCookieText(cookieText);
            String cookieUnb = parsedCookies.get("unb");
            if (unb == null || unb.isBlank() || cookieUnb == null || cookieUnb.isBlank()) {
                throw new BusinessException("无法从Cookie中提取UNB");
            }
            if (!unb.equals(cookieUnb)) {
                throw new BusinessException("UNB与Cookie不一致");
            }

            // 1. 更新账号的UNB
            XianyuAccount account = accountMapper.selectById(accountId);
            if (account == null) {
                throw new BusinessException("账号不存在");
            }

            if (account.getUnb() != null && !account.getUnb().isBlank() && !account.getUnb().equals(unb)) {
                throw new BusinessException("Cookie对应的闲鱼账号(UNB)与当前账号不一致，禁止覆盖，请重新选择正确账号");
            }
            LambdaQueryWrapper<XianyuAccount> ownerQuery = new LambdaQueryWrapper<>();
            ownerQuery.eq(XianyuAccount::getUnb, unb).ne(XianyuAccount::getId, accountId).last("LIMIT 1");
            XianyuAccount otherOwner = accountMapper.selectOne(ownerQuery);
            if (otherOwner != null) {
                throw new BusinessException("该闲鱼账号已存在，请勿重复绑定");
            }

            account.setUnb(unb);
            account.setUpdatedTime(getCurrentTimeString());
            accountMapper.updateById(account);

            // 2. 提取_m_h5_tk
            String mH5Tk = parsedCookies.get("_m_h5_tk");

            // 3. 查询现有Cookie
            LambdaQueryWrapper<XianyuCookie> cookieQuery = new LambdaQueryWrapper<>();
            cookieQuery.eq(XianyuCookie::getXianyuAccountId, accountId)
                    .orderByDesc(XianyuCookie::getCreatedTime)
                    .last("LIMIT 1");
            XianyuCookie cookie = cookieMapper.selectOne(cookieQuery);

            if (cookie != null) {
                // 更新现有Cookie
                cookieMapper.update(null, new LambdaUpdateWrapper<XianyuCookie>()
                        .eq(XianyuCookie::getId, cookie.getId())
                        .set(XianyuCookie::getCookieText, cookieText)
                        .set(XianyuCookie::getMH5Tk, mH5Tk)
                        .set(XianyuCookie::getCookieStatus, 1)
                        .set(XianyuCookie::getWebsocketToken, null)
                        .set(XianyuCookie::getTokenExpireTime, 0L)
                        .set(XianyuCookie::getExpireTime, getFutureTimeString(30))
                        .set(XianyuCookie::getUpdatedTime, getCurrentTimeString()));
                log.info("更新Cookie成功: accountId={}", accountId);
            } else {
                // 创建新Cookie
                cookie = new XianyuCookie();
                cookie.setXianyuAccountId(accountId);
                cookie.setCookieText(cookieText);
                cookie.setMH5Tk(mH5Tk);
                cookie.setCookieStatus(1);
                cookie.setWebsocketToken(null);
                cookie.setTokenExpireTime(0L);
                cookie.setExpireTime(getFutureTimeString(30));
                cookie.setCreatedTime(getCurrentTimeString());
                cookie.setUpdatedTime(getCurrentTimeString());
                cookieMapper.insert(cookie);
                log.info("创建Cookie成功: accountId={}", accountId);
            }

            if (account.getStatus() != null && account.getStatus() == -2) {
                account.setStatus(1);
                account.setUpdatedTime(getCurrentTimeString());
                accountMapper.updateById(account);
            }
            webSocketTokenService.clearCaptchaWait(accountId);
            if (mH5Tk != null && !mH5Tk.isBlank()) {
                riskGuardService.clearRiskStateManually(accountId, "管理员手动更新有效Cookie");
            }

            return true;

        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("更新账号Cookie失败: accountId={}", accountId, e);
            throw new BusinessException("更新账号Cookie失败", e);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateAccountAutoConnect(Long accountId, Integer autoConnect) {
        if (accountId == null || accountId <= 0) {
            throw new BusinessException("账号ID无效");
        }
        if (autoConnect == null || (autoConnect != 0 && autoConnect != 1)) {
            throw new BusinessException("autoConnect只能为0或1");
        }
        XianyuAccount account = accountMapper.selectById(accountId);
        if (account == null) {
            throw new BusinessException("账号不存在");
        }
        account.setAutoConnect(autoConnect);
        account.setUpdatedTime(getCurrentTimeString());
        return accountMapper.updateById(account) > 0;
    }
    
    @Override
    public String getOrGenerateDeviceId(Long accountId, String unb) {
        try {
            log.info("获取或生成设备ID: accountId={}, unb={}", accountId, unb);
            
            // 1. 查询账号
            XianyuAccount account = accountMapper.selectById(accountId);
            if (account == null) {
                log.warn("账号不存在: accountId={}", accountId);
                return null;
            }
            
            // 2. 检查是否已有设备ID
            String existingDeviceId = account.getDeviceId();
            if (existingDeviceId != null && !existingDeviceId.isEmpty()) {
                log.info("使用已有设备ID: accountId={}, deviceId={}", accountId, existingDeviceId);
                return existingDeviceId;
            }
            
            // 3. 生成新的设备ID
            String newDeviceId = com.feijimiao.xianyuassistant.utils.XianyuDeviceUtils.generateDeviceId(unb);
            log.info("生成新设备ID: accountId={}, unb={}, deviceId={}", accountId, unb, newDeviceId);
            
            // 4. 保存到数据库
            account.setDeviceId(newDeviceId);
            account.setUpdatedTime(getCurrentTimeString());
            accountMapper.updateById(account);
            log.info("设备ID已保存到数据库: accountId={}, deviceId={}", accountId, newDeviceId);
            
            return newDeviceId;
            
        } catch (Exception e) {
            log.error("获取或生成设备ID失败: accountId={}, unb={}", accountId, unb, e);
            return null;
        }
    }
    
    @Override
    public boolean updateDeviceId(Long accountId, String deviceId) {
        try {
            log.info("更新设备ID: accountId={}, deviceId={}", accountId, deviceId);
            
            // 查询账号
            XianyuAccount account = accountMapper.selectById(accountId);
            if (account == null) {
                log.warn("账号不存在: accountId={}", accountId);
                return false;
            }
            
            // 更新设备ID
            account.setDeviceId(deviceId);
            account.setUpdatedTime(getCurrentTimeString());
            accountMapper.updateById(account);
            
            log.info("设备ID更新成功: accountId={}, deviceId={}", accountId, deviceId);
            return true;
            
        } catch (Exception e) {
            log.error("更新设备ID失败: accountId={}, deviceId={}", accountId, deviceId, e);
            return false;
        }
    }
    
    @Override
    public String getXianyuUserId(Long accountId) {
        try {
            // 查询账号
            XianyuAccount account = accountMapper.selectById(accountId);
            if (account == null) {
                log.warn("账号不存在: accountId={}", accountId);
                return null;
            }
            
            // UNB就是闲鱼用户ID
            String unb = account.getUnb();
            log.debug("获取闲鱼用户ID: accountId={}, unb={}", accountId, unb);
            return unb;
            
        } catch (Exception e) {
            log.error("获取闲鱼用户ID失败: accountId={}", accountId, e);
            return null;
        }
    }
}
