package com.feijimiao.xianyuassistant.service;

import com.feijimiao.xianyuassistant.entity.bo.KeywordReplyRuleBO;

import java.util.List;

public interface KeywordReplyService {

    List<KeywordReplyRuleBO> getRules(Long accountId, String xyGoodsId);

    KeywordReplyRuleBO addRule(Long accountId, String xyGoodsId, String keyword);

    void deleteRule(Long accountId, Long ruleId);

    void updateKeyword(Long accountId, Long ruleId, String keyword);

    void updateMatchMode(Long accountId, Long ruleId, Integer matchMode);

    KeywordReplyRuleBO ensureFallbackRule(Long accountId, String xyGoodsId);

    KeywordReplyRuleBO.KeywordReplyContentBO addContent(Long accountId, Long ruleId, String replyText, String replyImageUrl);

    void updateContent(Long accountId, Long contentId, String replyText, String replyImageUrl);

    void deleteContent(Long accountId, Long contentId);

    List<KeywordReplyRuleBO> matchKeyword(Long accountId, String xyGoodsId, String message);

    boolean isKeywordReplyEnabled(Long accountId, String xyGoodsId);
}
