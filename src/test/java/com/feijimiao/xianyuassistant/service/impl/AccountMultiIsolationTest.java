package com.feijimiao.xianyuassistant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.controller.DataPanelController;
import com.feijimiao.xianyuassistant.controller.dto.DataPanelStatsRespDTO;
import com.feijimiao.xianyuassistant.controller.dto.KamiConfigReqDTO;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoDeliveryConfig;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.entity.XianyuCookie;
import com.feijimiao.xianyuassistant.exception.BusinessException;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuCookieMapper;
import com.feijimiao.xianyuassistant.service.AutoDeliveryService;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.KamiConfigService;
import com.feijimiao.xianyuassistant.service.WebSocketTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AccountMultiIsolationTest {

    private static final Path DATABASE_PATH = Path.of(System.getProperty("java.io.tmpdir"),
            "xianyu-account-multi-" + UUID.randomUUID() + ".db").toAbsolutePath();

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE_PATH);
    }

    @Autowired
    private AccountService accountService;
    @Autowired
    private XianyuAccountMapper accountMapper;
    @Autowired
    private XianyuCookieMapper cookieMapper;
    @Autowired
    private WebSocketTokenService tokenService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private AutoDeliveryService autoDeliveryService;
    @Autowired
    private KamiConfigService kamiConfigService;
    @Autowired
    private DataPanelController dataPanelController;

    @Autowired
    private com.feijimiao.xianyuassistant.cache.CacheService cacheService;

    @Test
    void rejectsCrossAccountCookieAndClearsOldTokenAndCaptchaWait() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String unbA = "account-a-" + suffix;
        String unbB = "account-b-" + suffix;
        Long accountA = accountService.saveAccountAndCookie("账号A", unbA, cookie(unbA, "old-token_a"));
        Long accountB = accountService.saveAccountAndCookie("账号B", unbB, cookie(unbB, "old-token_b"));

        assertThatThrownBy(() -> accountService.updateAccountCookie(accountA, unbB, cookie(unbB, "wrong-token")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("UNB")
                .hasMessageContaining("不一致");
        assertThat(accountMapper.selectCount(new LambdaQueryWrapper<XianyuAccount>()
                .eq(XianyuAccount::getUnb, unbB))).isEqualTo(1);
        assertThat(accountMapper.selectById(accountA).getUnb()).isEqualTo(unbA);

        XianyuCookie storedCookie = cookieMapper.selectOne(new LambdaQueryWrapper<XianyuCookie>()
                .eq(XianyuCookie::getXianyuAccountId, accountA).last("LIMIT 1"));
        storedCookie.setWebsocketToken("stale-websocket-token");
        storedCookie.setTokenExpireTime(123456L);
        cookieMapper.updateById(storedCookie);

        @SuppressWarnings("unchecked")
        Map<Long, String> pendingCaptchaAccounts = (Map<Long, String>) ReflectionTestUtils.getField(
                tokenService, "pendingCaptchaAccounts");
        assertThat(pendingCaptchaAccounts).isNotNull();
        pendingCaptchaAccounts.put(accountA, "https://captcha.invalid/session");

        assertThat(accountService.updateAccountCookie(accountA, unbA, cookie(unbA, "fresh-token_a"))).isTrue();
        XianyuCookie refreshedCookie = cookieMapper.selectOne(new LambdaQueryWrapper<XianyuCookie>()
                .eq(XianyuCookie::getXianyuAccountId, accountA).last("LIMIT 1"));
        assertThat(refreshedCookie.getWebsocketToken()).isNull();
        assertThat(refreshedCookie.getTokenExpireTime()).isZero();
        assertThat(pendingCaptchaAccounts).doesNotContainKey(accountA);
        assertThat(accountMapper.selectById(accountB).getUnb()).isEqualTo(unbB);
    }

    @Test
    void deletesAllRelatedRowsForOneAccountAndPreservesAnotherAccount() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String unbA = "delete-a-" + suffix;
        String unbB = "delete-b-" + suffix;
        Long accountA = accountService.saveAccountAndCookie("删除A", unbA, cookie(unbA, "delete-token_a"));
        Long accountB = accountService.saveAccountAndCookie("保留B", unbB, cookie(unbB, "keep-token_b"));
        long configA = insertRelatedRows(accountA, "a-" + suffix);
        long configB = insertRelatedRows(accountB, "b-" + suffix);

        assertThat(accountService.deleteAccountAndRelatedData(accountA)).isTrue();
        assertThat(accountMapper.selectById(accountA)).isNull();
        assertDirectAccountRows(accountA, 0);
        assertChildRows(configA, "a-" + suffix, 0);

        assertThat(accountMapper.selectById(accountB)).isNotNull();
        assertDirectAccountRows(accountB, 1);
        assertChildRows(configB, "b-" + suffix, 1);
    }

    @Test
    void rejectsCrossAccountKamiBindingAndConfigUpdates() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String unbA = "kami-a-" + suffix;
        String unbB = "kami-b-" + suffix;
        Long accountA = accountService.saveAccountAndCookie("卡密账号A", unbA, cookie(unbA, "kami-a-token"));
        Long accountB = accountService.saveAccountAndCookie("卡密账号B", unbB, cookie(unbB, "kami-b-token"));
        long configIdB = accountB * 1000 + 71;
        jdbcTemplate.update("INSERT INTO xianyu_kami_config(id, xianyu_account_id, alias_name) VALUES (?, ?, ?)",
                configIdB, accountB, "仅属于B");

        XianyuGoodsAutoDeliveryConfig deliveryConfig = new XianyuGoodsAutoDeliveryConfig();
        deliveryConfig.setXianyuAccountId(accountA);
        deliveryConfig.setXyGoodsId("goods-" + suffix);
        deliveryConfig.setDeliveryMode(2);
        deliveryConfig.setKamiConfigIds(String.valueOf(configIdB));
        assertThatThrownBy(() -> autoDeliveryService.saveOrUpdateAutoDeliveryConfig(deliveryConfig))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不属于当前账号");

        KamiConfigReqDTO updateReq = new KamiConfigReqDTO();
        updateReq.setId(configIdB);
        updateReq.setXianyuAccountId(accountA);
        updateReq.setAliasName("越权覆盖");
        ResultObject<?> updateResult = kamiConfigService.createOrUpdateConfig(updateReq);
        assertThat(updateResult.getCode()).isEqualTo(500);
        assertThat(jdbcTemplate.queryForObject("SELECT alias_name FROM xianyu_kami_config WHERE id = ?", String.class,
                configIdB)).isEqualTo("仅属于B");
    }

    @Test
    void dataPanelFiltersByAccountAndUsesIsolatedCacheKeys() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String unbA = "panel-a-" + suffix;
        String unbB = "panel-b-" + suffix;
        Long accountA = accountService.saveAccountAndCookie("看板账号A", unbA, cookie(unbA, "panel-a-token"));
        Long accountB = accountService.saveAccountAndCookie("看板账号B", unbB, cookie(unbB, "panel-b-token"));
        String date = LocalDate.now().minusDays(3).format(DateTimeFormatter.ISO_LOCAL_DATE);

        insertPanelOrder(accountA, "a-" + suffix, date, 1);
        insertPanelOrder(accountB, "b1-" + suffix, date, 1);
        insertPanelOrder(accountB, "b2-" + suffix, date, -1);
        jdbcTemplate.update("INSERT INTO xianyu_goods_auto_reply_record "
                        + "(xianyu_account_id, xy_goods_id, s_id, pnm_id, create_time) VALUES (?, ?, ?, ?, ?)",
                accountA, "goods-a-" + suffix, "sid-a-" + suffix, "reply-a-" + suffix, date + " 10:00:00");
        jdbcTemplate.update("INSERT INTO xianyu_goods_auto_reply_record "
                        + "(xianyu_account_id, xy_goods_id, s_id, pnm_id, create_time) VALUES (?, ?, ?, ?, ?)",
                accountB, "goods-b-" + suffix, "sid-b-" + suffix, "reply-b1-" + suffix, date + " 10:00:00");
        jdbcTemplate.update("INSERT INTO xianyu_goods_auto_reply_record "
                        + "(xianyu_account_id, xy_goods_id, s_id, pnm_id, create_time) VALUES (?, ?, ?, ?, ?)",
                accountB, "goods-b-" + suffix, "sid-b-" + suffix, "reply-b2-" + suffix, date + " 11:00:00");

        DataPanelController.StatsReq reqA = new DataPanelController.StatsReq();
        reqA.setDate(date);
        reqA.setXianyuAccountId(accountA);
        DataPanelController.StatsReq reqB = new DataPanelController.StatsReq();
        reqB.setDate(date);
        reqB.setXianyuAccountId(accountB);
        DataPanelController.StatsReq reqAll = new DataPanelController.StatsReq();
        reqAll.setDate(date);

        ResultObject<DataPanelStatsRespDTO> statsA = dataPanelController.getDataPanelStats(reqA);
        ResultObject<DataPanelStatsRespDTO> statsB = dataPanelController.getDataPanelStats(reqB);
        ResultObject<DataPanelStatsRespDTO> statsAll = dataPanelController.getDataPanelStats(reqAll);
        assertThat(statsA.getData().getOrderCount()).isEqualTo(1);
        assertThat(statsA.getData().getDeliverySuccessCount()).isEqualTo(1);
        assertThat(statsA.getData().getAiReplyCount()).isEqualTo(1);
        assertThat(statsB.getData().getOrderCount()).isEqualTo(2);
        assertThat(statsB.getData().getDeliveryFailCount()).isEqualTo(1);
        assertThat(statsB.getData().getAiReplyCount()).isEqualTo(2);
        assertThat(statsAll.getData().getOrderCount()).isEqualTo(3);
        assertThat(statsAll.getData().getAiReplyCount()).isEqualTo(3);
        assertThat(cacheService.containsKey("dataPanelStats:" + accountA + ":" + date)).isTrue();
        assertThat(cacheService.containsKey("dataPanelStats:" + accountB + ":" + date)).isTrue();
        assertThat(cacheService.containsKey("dataPanelStats:all:" + date)).isTrue();
    }

    private void insertPanelOrder(Long accountId, String pnmId, String date, int state) {
        jdbcTemplate.update("INSERT INTO xianyu_goods_order "
                        + "(xianyu_account_id, xy_goods_id, pnm_id, state, confirm_state, create_time) "
                        + "VALUES (?, ?, ?, ?, 1, ?)",
                accountId, "panel-goods-" + pnmId, "panel-pnm-" + pnmId, state, date + " 12:00:00");
    }

    private long insertRelatedRows(Long accountId, String suffix) {
        long configId = accountId * 1000 + 11;
        long itemId = accountId * 1000 + 12;
        long keywordRuleId = accountId * 1000 + 13;
        long goodsRowId = accountId * 1000 + 14;
        String goodsId = "goods-" + suffix;

        jdbcTemplate.update("INSERT INTO xianyu_kami_config(id, xianyu_account_id, alias_name) VALUES (?, ?, ?)",
                configId, accountId, "kami-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_kami_item(id, kami_config_id, kami_content) VALUES (?, ?, ?)",
                itemId, configId, "item-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_kami_usage_record(kami_config_id, kami_item_id, xianyu_account_id, kami_content) VALUES (?, ?, ?, ?)",
                configId, itemId, accountId, "usage-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_keyword_reply_rule(id, xianyu_account_id, xy_goods_id, keyword) VALUES (?, ?, ?, ?)",
                keywordRuleId, accountId, goodsId, "keyword-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_keyword_reply_content(rule_id, reply_text) VALUES (?, ?)",
                keywordRuleId, "reply-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_goods_sku(id, xy_goods_id, xianyu_account_id) VALUES (?, ?, ?)",
                "sku-" + suffix, goodsId, accountId);
        jdbcTemplate.update("INSERT INTO xianyu_goods_sku_property(id, xy_goods_id, property_id, property_text, value_id, value_text, xianyu_account_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "prop-" + suffix, goodsId, 1, "property", 1, "value", accountId);
        jdbcTemplate.update("INSERT INTO xianyu_human_intervention_record(xianyu_account_id, xy_goods_id, s_id, end_time) VALUES (?, ?, ?, datetime('now','localtime','+1 day'))",
                accountId, goodsId, "sid-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_order_reconciliation(xianyu_account_id, order_id, kind) VALUES (?, ?, ?)",
                accountId, "order-" + suffix, "test");
        jdbcTemplate.update("INSERT INTO xianyu_chat_message(xianyu_account_id, pnm_id, complete_msg) VALUES (?, ?, ?)",
                accountId, "pnm-" + suffix, "{}");
        jdbcTemplate.update("INSERT INTO xianyu_goods_auto_reply_record(xianyu_account_id, xy_goods_id) VALUES (?, ?)",
                accountId, goodsId);
        jdbcTemplate.update("INSERT INTO xianyu_goods_order(xianyu_account_id, xy_goods_id, pnm_id) VALUES (?, ?, ?)",
                accountId, goodsId, "order-pnm-" + suffix);
        jdbcTemplate.update("INSERT INTO xianyu_goods_auto_delivery_config(xianyu_account_id, xy_goods_id) VALUES (?, ?)",
                accountId, goodsId);
        jdbcTemplate.update("INSERT INTO xianyu_goods_config(xianyu_account_id, xy_goods_id) VALUES (?, ?)",
                accountId, goodsId);
        jdbcTemplate.update("INSERT INTO xianyu_goods(id, xy_good_id, xianyu_account_id) VALUES (?, ?, ?)",
                goodsRowId, goodsId, accountId);
        jdbcTemplate.update("INSERT INTO xianyu_operation_log(xianyu_account_id, operation_desc) VALUES (?, ?)",
                accountId, "operation-" + suffix);
        return configId;
    }

    private void assertDirectAccountRows(Long accountId, int expected) {
        for (String table : new String[]{"xianyu_cookie", "xianyu_kami_config", "xianyu_kami_usage_record",
                "xianyu_keyword_reply_rule", "xianyu_goods_sku", "xianyu_goods_sku_property",
                "xianyu_human_intervention_record", "xianyu_order_reconciliation", "xianyu_risk_control_log",
                "xianyu_account_risk_state", "xianyu_chat_message", "xianyu_goods_auto_reply_record",
                "xianyu_goods_order", "xianyu_goods_auto_delivery_config", "xianyu_goods_config",
                "xianyu_goods", "xianyu_operation_log"}) {
            Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table
                    + " WHERE xianyu_account_id = ?", Integer.class, accountId);
            assertThat(count).as(table + " for account " + accountId).isEqualTo(expected);
        }
    }

    private void assertChildRows(long configId, String suffix, int expected) {
        assertThat(count("SELECT COUNT(*) FROM xianyu_kami_item WHERE kami_config_id = ?", configId)).isEqualTo(expected);
        assertThat(count("SELECT COUNT(*) FROM xianyu_keyword_reply_content WHERE reply_text = ?", "reply-" + suffix)).isEqualTo(expected);
    }

    private int count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Integer.class, args);
    }

    private String cookie(String unb, String token) {
        return "unb=" + unb + "; _m_h5_tk=" + token + "_enc";
    }
}
