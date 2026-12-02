package com.feijimiao.xianyuassistant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuKeywordReplyContent;
import com.feijimiao.xianyuassistant.entity.XianyuKeywordReplyRule;
import com.feijimiao.xianyuassistant.exception.BusinessException;
import com.feijimiao.xianyuassistant.entity.bo.KeywordReplyRuleBO;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKeywordReplyContentMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuKeywordReplyRuleMapper;
import com.feijimiao.xianyuassistant.service.KeywordReplyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
public class KeywordReplyServiceImpl implements KeywordReplyService {

    @Autowired
    private XianyuKeywordReplyRuleMapper ruleMapper;

    @Autowired
    private XianyuKeywordReplyContentMapper contentMapper;

    @Autowired
    private XianyuGoodsConfigMapper goodsConfigMapper;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper accountMapper;

    @Autowired
    private com.feijimiao.xianyuassistant.mapper.XianyuGoodsInfoMapper goodsInfoMapper;

    @Override
    public List<KeywordReplyRuleBO> getRules(Long accountId, String xyGoodsId) {
        if (!ownsGoods(accountId, xyGoodsId)) {
            return Collections.emptyList();
        }
        List<XianyuKeywordReplyRule> rules = ruleMapper.selectByAccountAndGoodsId(accountId, xyGoodsId);
        if (rules == null || rules.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> ruleIds = rules.stream().map(XianyuKeywordReplyRule::getId).collect(Collectors.toList());
        List<XianyuKeywordReplyContent> allContents = new ArrayList<>();
        for (Long ruleId : ruleIds) {
            List<XianyuKeywordReplyContent> contents = contentMapper.selectByRuleId(ruleId);
            if (contents != null) {
                allContents.addAll(contents);
            }
        }
        Map<Long, List<XianyuKeywordReplyContent>> contentMap = allContents.stream()
                .collect(Collectors.groupingBy(XianyuKeywordReplyContent::getRuleId));

        return rules.stream().map(rule -> toRuleBO(rule, contentMap.getOrDefault(rule.getId(), Collections.emptyList())))
                .collect(Collectors.toList());
    }

    @Override
    public KeywordReplyRuleBO addRule(Long accountId, String xyGoodsId, String keyword) {
        requireOwnedGoods(accountId, xyGoodsId);
        XianyuKeywordReplyRule existing = ruleMapper.selectByKeyword(accountId, xyGoodsId, keyword);
        if (existing != null) {
            return toRuleBO(existing, Collections.emptyList());
        }

        XianyuKeywordReplyRule rule = new XianyuKeywordReplyRule();
        rule.setXianyuAccountId(accountId);
        rule.setXyGoodsId(xyGoodsId);
        rule.setKeyword(keyword);
        rule.setMatchMode(1);
        rule.setIsFallback(0);
        ruleMapper.insert(rule);

        KeywordReplyRuleBO bo = new KeywordReplyRuleBO();
        bo.setId(rule.getId());
        bo.setXianyuAccountId(accountId);
        bo.setXyGoodsId(xyGoodsId);
        bo.setKeyword(keyword);
        bo.setMatchMode(1);
        bo.setIsFallback(0);
        bo.setContents(Collections.emptyList());
        return bo;
    }

    @Override
    public void deleteRule(Long accountId, Long ruleId) {
        requireOwnedRule(accountId, ruleId);
        contentMapper.deleteByRuleId(ruleId);
        ruleMapper.deleteById(ruleId);
    }

    @Override
    public void updateKeyword(Long accountId, Long ruleId, String keyword) {
        XianyuKeywordReplyRule rule = requireOwnedRule(accountId, ruleId);
        rule.setKeyword(keyword);
        ruleMapper.updateById(rule);
    }

    @Override
    public void updateMatchMode(Long accountId, Long ruleId, Integer matchMode) {
        XianyuKeywordReplyRule rule = requireOwnedRule(accountId, ruleId);
        rule.setMatchMode(matchMode);
        ruleMapper.updateById(rule);
    }

    @Override
    public KeywordReplyRuleBO ensureFallbackRule(Long accountId, String xyGoodsId) {
        requireOwnedGoods(accountId, xyGoodsId);
        XianyuKeywordReplyRule existing = ruleMapper.selectFallback(accountId, xyGoodsId);
        if (existing != null) {
            List<XianyuKeywordReplyContent> contents = contentMapper.selectByRuleId(existing.getId());
            return toRuleBO(existing, contents != null ? contents : Collections.emptyList());
        }

        XianyuKeywordReplyRule rule = new XianyuKeywordReplyRule();
        rule.setXianyuAccountId(accountId);
        rule.setXyGoodsId(xyGoodsId);
        rule.setKeyword("__fallback__");
        rule.setMatchMode(1);
        rule.setIsFallback(1);
        ruleMapper.insert(rule);

        KeywordReplyRuleBO bo = new KeywordReplyRuleBO();
        bo.setId(rule.getId());
        bo.setXianyuAccountId(accountId);
        bo.setXyGoodsId(xyGoodsId);
        bo.setKeyword("__fallback__");
        bo.setMatchMode(1);
        bo.setIsFallback(1);
        bo.setContents(Collections.emptyList());
        return bo;
    }

    @Override
    public KeywordReplyRuleBO.KeywordReplyContentBO addContent(Long accountId, Long ruleId,
                                                               String replyText, String replyImageUrl) {
        requireOwnedRule(accountId, ruleId);
        XianyuKeywordReplyContent content = new XianyuKeywordReplyContent();
        content.setRuleId(ruleId);
        content.setReplyText(replyText);
        content.setReplyImageUrl(replyImageUrl);
        contentMapper.insert(content);

        KeywordReplyRuleBO.KeywordReplyContentBO bo = new KeywordReplyRuleBO.KeywordReplyContentBO();
        bo.setId(content.getId());
        bo.setRuleId(ruleId);
        bo.setReplyText(replyText);
        bo.setReplyImageUrl(replyImageUrl);
        return bo;
    }

    @Override
    public void updateContent(Long accountId, Long contentId, String replyText, String replyImageUrl) {
        XianyuKeywordReplyContent content = requireOwnedContent(accountId, contentId);
        content.setReplyText(replyText);
        content.setReplyImageUrl(replyImageUrl);
        contentMapper.updateById(content);
    }

    @Override
    public void deleteContent(Long accountId, Long contentId) {
        requireOwnedContent(accountId, contentId);
        contentMapper.deleteById(contentId);
    }

    @Override
    public List<KeywordReplyRuleBO> matchKeyword(Long accountId, String xyGoodsId, String message) {
        if (message == null || message.trim().isEmpty()) {
            return Collections.emptyList();
        }

        String msg = message.trim();

        List<XianyuKeywordReplyRule> exactMatches = ruleMapper.matchExact(accountId, xyGoodsId, msg);
        List<XianyuKeywordReplyRule> fuzzyMatches = ruleMapper.matchFuzzy(accountId, xyGoodsId, msg);

        Set<Long> matchedIds = new HashSet<>();
        List<XianyuKeywordReplyRule> allMatches = new ArrayList<>();
        for (XianyuKeywordReplyRule r : exactMatches) {
            if (matchedIds.add(r.getId())) {
                allMatches.add(r);
            }
        }
        for (XianyuKeywordReplyRule r : fuzzyMatches) {
            if (matchedIds.add(r.getId())) {
                allMatches.add(r);
            }
        }

        if (!allMatches.isEmpty()) {
            return allMatches.stream().map(rule -> {
                List<XianyuKeywordReplyContent> contents = contentMapper.selectByRuleId(rule.getId());
                return toRuleBO(rule, contents != null ? contents : Collections.emptyList());
            }).collect(Collectors.toList());
        }

        XianyuKeywordReplyRule fallback = ruleMapper.selectFallback(accountId, xyGoodsId);
        if (fallback != null) {
            List<XianyuKeywordReplyContent> contents = contentMapper.selectByRuleId(fallback.getId());
            if (contents != null && !contents.isEmpty()) {
                return Collections.singletonList(toRuleBO(fallback, contents));
            }
        }

        return Collections.emptyList();
    }

    @Override
    public boolean isKeywordReplyEnabled(Long accountId, String xyGoodsId) {
        if (accountId == null || xyGoodsId == null) {
            return false;
        }
        try {
            XianyuGoodsConfig config = goodsConfigMapper.selectByAccountAndGoodsId(accountId, xyGoodsId);
            return config != null && config.getXianyuKeywordReplyOn() != null && config.getXianyuKeywordReplyOn() == 1;
        } catch (Exception e) {
            log.error("检查关键词回复开关异常: accountId={}, xyGoodsId={}", accountId, xyGoodsId, e);
            return false;
        }
    }

    private KeywordReplyRuleBO toRuleBO(XianyuKeywordReplyRule rule, List<XianyuKeywordReplyContent> contents) {
        KeywordReplyRuleBO bo = new KeywordReplyRuleBO();
        bo.setId(rule.getId());
        bo.setXianyuAccountId(rule.getXianyuAccountId());
        bo.setXyGoodsId(rule.getXyGoodsId());
        bo.setKeyword(rule.getKeyword());
        bo.setMatchMode(rule.getMatchMode());
        bo.setIsFallback(rule.getIsFallback());
        bo.setContents(contents.stream().map(c -> {
            KeywordReplyRuleBO.KeywordReplyContentBO cbo = new KeywordReplyRuleBO.KeywordReplyContentBO();
            cbo.setId(c.getId());
            cbo.setRuleId(c.getRuleId());
            cbo.setReplyText(c.getReplyText());
            cbo.setReplyImageUrl(c.getReplyImageUrl());
            return cbo;
        }).collect(Collectors.toList()));
        return bo;
    }

    private boolean accountExists(Long accountId) {
        return accountId != null && accountId > 0 && accountMapper.selectById(accountId) != null;
    }

    private boolean ownsGoods(Long accountId, String xyGoodsId) {
        if (!accountExists(accountId) || xyGoodsId == null || xyGoodsId.isBlank()) {
            return false;
        }
        return goodsInfoMapper.selectCount(new LambdaQueryWrapper<com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo>()
                .eq(com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo::getXianyuAccountId, accountId)
                .eq(com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo::getXyGoodId, xyGoodsId)) > 0;
    }

    private void requireOwnedGoods(Long accountId, String xyGoodsId) {
        if (!ownsGoods(accountId, xyGoodsId)) {
            throw new BusinessException("商品不存在或不属于当前账号");
        }
    }

    private XianyuKeywordReplyRule requireOwnedRule(Long accountId, Long ruleId) {
        if (!accountExists(accountId) || ruleId == null || ruleId <= 0) {
            throw new BusinessException("关键词规则不存在或不属于当前账号");
        }
        XianyuKeywordReplyRule rule = ruleMapper.selectById(ruleId);
        if (rule == null || !accountId.equals(rule.getXianyuAccountId())) {
            throw new BusinessException("关键词规则不存在或不属于当前账号");
        }
        return rule;
    }

    private XianyuKeywordReplyContent requireOwnedContent(Long accountId, Long contentId) {
        if (!accountExists(accountId) || contentId == null || contentId <= 0) {
            throw new BusinessException("关键词回复内容不存在或不属于当前账号");
        }
        XianyuKeywordReplyContent content = contentMapper.selectById(contentId);
        if (content == null) {
            throw new BusinessException("关键词回复内容不存在或不属于当前账号");
        }
        XianyuKeywordReplyRule rule = ruleMapper.selectById(content.getRuleId());
        if (rule == null || !accountId.equals(rule.getXianyuAccountId())) {
            throw new BusinessException("关键词回复内容不存在或不属于当前账号");
        }
        return content;
    }
}
