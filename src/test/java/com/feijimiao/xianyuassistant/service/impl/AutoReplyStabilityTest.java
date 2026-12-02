package com.feijimiao.xianyuassistant.service.impl;

import com.feijimiao.xianyuassistant.event.chatMessageEvent.ChatMessageData;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsConfig;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsInfo;
import com.feijimiao.xianyuassistant.entity.XianyuGoodsAutoReplyRecord;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsConfigMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsInfoMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuGoodsAutoReplyRecordMapper;
import com.feijimiao.xianyuassistant.mapper.XianyuChatMessageMapper;
import com.feijimiao.xianyuassistant.service.AccountMtopPacer;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.SentMessageSaveService;
import com.feijimiao.xianyuassistant.service.AccountService;
import com.feijimiao.xianyuassistant.service.WebSocketService;
import com.feijimiao.xianyuassistant.service.reply.ReplyStrategy;
import com.feijimiao.xianyuassistant.service.reply.ReplyStrategyResolver;
import com.feijimiao.xianyuassistant.service.AutoReplyService;
import com.feijimiao.xianyuassistant.service.reply.AutoReplyDelayServiceImpl;
import com.feijimiao.xianyuassistant.service.reply.HumanTakeoverManager;
import com.feijimiao.xianyuassistant.service.reply.ReplyConfigProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AutoReplyStabilityTest {

    @Mock private AutoReplyService autoReplyService;
    @Mock private HumanTakeoverManager takeoverManager;
    @Mock private ReplyConfigProvider configProvider;
    @Mock private XianyuGoodsConfigMapper goodsConfigMapper;
    @Mock private XianyuGoodsInfoMapper goodsInfoMapper;
    @Mock private XianyuGoodsAutoReplyRecordMapper replyRecordMapper;
    @Mock private XianyuChatMessageMapper chatMessageMapper;
    @Mock private WebSocketService webSocketService;
    @Mock private AccountRiskGuardService riskGuardService;
    @Mock private AccountMtopPacer pacer;
    @Mock private SentMessageSaveService sentMessageSaveService;
    @Mock private AccountService accountService;
    @Mock private ReplyStrategyResolver replyStrategyResolver;
    @Mock private ReplyStrategy replyStrategy;

    private AutoReplyDelayServiceImpl createService() {
        AutoReplyDelayServiceImpl service = new AutoReplyDelayServiceImpl();
        ReflectionTestUtils.setField(service, "autoReplyService", autoReplyService);
        ReflectionTestUtils.setField(service, "takeoverManager", takeoverManager);
        ReflectionTestUtils.setField(service, "configProvider", configProvider);
        ReflectionTestUtils.setField(service, "delayJitterSeconds", (java.util.function.IntSupplier) () -> 0);
        service.init();
        return service;
    }

    @AfterEach
    void resetMocks() {
        org.mockito.Mockito.reset(autoReplyService, takeoverManager, configProvider);
    }

    @Test
    void mergesThreeMessagesFromSameSessionIntoOneReply() {
        AutoReplyDelayServiceImpl service = createService();
        try {
            when(takeoverManager.isTakenOver(1L, "buyer@goofish")).thenReturn(false);
            when(configProvider.getDelaySeconds(1L, "goods")).thenReturn(1);

            service.submitDelayTask(message("one", "buyer@goofish"));
            service.submitDelayTask(message("two", "buyer@goofish"));
            service.submitDelayTask(message("three", "buyer@goofish"));

            ArgumentCaptor<List<ChatMessageData>> captor = ArgumentCaptor.forClass(List.class);
            verify(autoReplyService, timeout(2500).times(1)).executeAutoReply(captor.capture());
            assertThat(captor.getValue()).extracting(ChatMessageData::getMsgContent)
                    .containsExactly("one", "two", "three");
            assertThat(service.getPendingTaskCount()).isZero();
        } finally {
            service.shutdown();
        }
    }

    @Test
    void slowReplyWorkersDoNotBlockSchedulerFromStartingAnotherSession() throws Exception {
        AutoReplyDelayServiceImpl service = createService();
        CountDownLatch slowRepliesStarted = new CountDownLatch(2);
        CountDownLatch releaseSlowReplies = new CountDownLatch(1);
        CountDownLatch fastReplyStarted = new CountDownLatch(1);
        try {
            when(takeoverManager.isTakenOver(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString()))
                    .thenReturn(false);
            when(configProvider.getDelaySeconds(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString()))
                    .thenReturn(0);
            doAnswer(invocation -> {
                List<ChatMessageData> messages = invocation.getArgument(0);
                String content = messages.get(0).getMsgContent();
                if (content.startsWith("slow")) {
                    slowRepliesStarted.countDown();
                    releaseSlowReplies.await(3, TimeUnit.SECONDS);
                } else {
                    fastReplyStarted.countDown();
                }
                return null;
            }).when(autoReplyService).executeAutoReply(anyList());

            service.submitDelayTask(message("slow-one", "session-one"));
            service.submitDelayTask(message("slow-two", "session-two"));
            service.submitDelayTask(message("keyword-fast", "session-three"));

            assertThat(slowRepliesStarted.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(fastReplyStarted.await(1, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseSlowReplies.countDown();
            service.shutdown();
        }
    }

    @Test
    void strategyExceptionClosesInsertedReplyRecordAsFailed() {
        AutoReplyServiceImpl replyService = new AutoReplyServiceImpl();
        ReflectionTestUtils.setField(replyService, "goodsConfigMapper", goodsConfigMapper);
        ReflectionTestUtils.setField(replyService, "goodsInfoMapper", goodsInfoMapper);
        ReflectionTestUtils.setField(replyService, "autoReplyRecordMapper", replyRecordMapper);
        ReflectionTestUtils.setField(replyService, "chatMessageMapper", chatMessageMapper);
        ReflectionTestUtils.setField(replyService, "webSocketService", webSocketService);
        ReflectionTestUtils.setField(replyService, "accountRiskGuardService", riskGuardService);
        ReflectionTestUtils.setField(replyService, "accountMtopPacer", pacer);
        ReflectionTestUtils.setField(replyService, "sentMessageSaveService", sentMessageSaveService);
        ReflectionTestUtils.setField(replyService, "accountService", accountService);
        ReflectionTestUtils.setField(replyService, "replyStrategyResolver", replyStrategyResolver);

        XianyuGoodsConfig config = new XianyuGoodsConfig();
        config.setXianyuAutoReplyOn(1);
        when(riskGuardService.isOperationAllowed(1L, "WS_SEND")).thenReturn(true);
        when(webSocketService.isConnected(1L)).thenReturn(true);
        when(goodsConfigMapper.selectByAccountAndGoodsId(1L, "goods")).thenReturn(config);
        XianyuGoodsInfo goodsInfo = new XianyuGoodsInfo();
        goodsInfo.setId(4L);
        when(goodsInfoMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(goodsInfo);
        when(replyStrategyResolver.resolve(org.mockito.ArgumentMatchers.anyList())).thenReturn(replyStrategy);
        org.mockito.Mockito.doAnswer(invocation -> {
            XianyuGoodsAutoReplyRecord record = invocation.getArgument(0);
            record.setId(77L);
            return 1;
        }).when(replyRecordMapper).insert(org.mockito.ArgumentMatchers.any(XianyuGoodsAutoReplyRecord.class));
        when(replyStrategy.execute(org.mockito.ArgumentMatchers.anyList())).thenThrow(new IllegalStateException("mock strategy failure"));

        replyService.executeAutoReply(message("buyer text", "buyer@goofish"));

        verify(replyRecordMapper).updateStateAndContent(77L, -1, null);
    }

    private ChatMessageData message(String content, String sid) {
        ChatMessageData message = new ChatMessageData();
        message.setXianyuAccountId(1L);
        message.setXyGoodsId("goods");
        message.setSId(sid);
        message.setPnmId(content);
        message.setMsgContent(content);
        return message;
    }
}
