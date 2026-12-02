package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.common.ResultObject;
import com.feijimiao.xianyuassistant.controller.dto.MsgContextReqDTO;
import com.feijimiao.xianyuassistant.controller.dto.MsgDTO;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.ChatMessageService;
import com.feijimiao.xianyuassistant.service.ManualModeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ChatMessageIsolationTest {

    private static final Path DATABASE_PATH = Path.of(System.getProperty("java.io.tmpdir"),
            "xianyu-chat-isolation-" + UUID.randomUUID() + ".db").toAbsolutePath();

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE_PATH);
    }

    @Autowired private AccountService accountService;
    @Autowired private ChatMessageService chatMessageService;
    @Autowired private ManualModeService manualModeService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void sameSidContextAndManualModeRemainIsolatedByAccount() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Long accountA = accountService.saveAccountAndCookie("聊天A", "chat-a-" + suffix,
                "unb=chat-a-" + suffix + "; _m_h5_tk=token-a-" + suffix + "_enc");
        Long accountB = accountService.saveAccountAndCookie("聊天B", "chat-b-" + suffix,
                "unb=chat-b-" + suffix + "; _m_h5_tk=token-b-" + suffix + "_enc");
        String sid = "same-sid-" + suffix;

        for (int i = 0; i < 105; i++) {
            insertMessage(accountA, sid, "A-" + i, i + 1L);
        }
        insertMessage(accountB, sid, "B-1", 1001L);
        insertMessage(accountB, sid, "B-2", 1002L);

        MsgContextReqDTO req = new MsgContextReqDTO();
        req.setXianyuAccountId(accountA);
        req.setSid(sid);
        req.setLimit(999);
        req.setOffset(-10);

        ResultObject<?> result = chatMessageService.getContextMessages(req);
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isInstanceOf(List.class);
        List<?> rawMessages = (List<?>) result.getData();
        assertThat(rawMessages).hasSize(100);
        assertThat(rawMessages).allSatisfy(value -> {
            assertThat(value).isInstanceOf(MsgDTO.class);
            assertThat(((MsgDTO) value).getMsgContent()).startsWith("A-");
        });

        manualModeService.enterManualMode(accountA, sid);
        assertThat(manualModeService.isManualMode(accountA, sid)).isTrue();
        assertThat(manualModeService.isManualMode(accountB, sid)).isFalse();
        manualModeService.exitManualMode(accountA, sid);
        assertThat(manualModeService.isManualMode(accountA, sid)).isFalse();
    }

    @Test
    void contextRequestRequiresAnAccountId() {
        MsgContextReqDTO req = new MsgContextReqDTO();
        req.setSid("sid");
        ResultObject<?> result = chatMessageService.getContextMessages(req);
        assertThat(result.getCode()).isEqualTo(404);
        assertThat(result.getMsg()).contains("xianyuAccountId");
    }

    private void insertMessage(Long accountId, String sid, String pnmId, long messageTime) {
        jdbcTemplate.update("INSERT INTO xianyu_chat_message "
                        + "(xianyu_account_id, pnm_id, s_id, msg_content, complete_msg, message_time) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                accountId, pnmId, sid, pnmId, "{}", messageTime);
    }
}
