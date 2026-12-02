package com.feijimiao.xianyuassistant.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.feijimiao.xianyuassistant.controller.dto.StartupStatusDTO;
import com.feijimiao.xianyuassistant.entity.XianyuAccount;
import com.feijimiao.xianyuassistant.exception.CookieExpiredException;
import com.feijimiao.xianyuassistant.mapper.XianyuAccountMapper;
import com.feijimiao.xianyuassistant.service.AccountRiskGuardService;
import com.feijimiao.xianyuassistant.service.AccountStartupCoordinator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;

class AccountStartupCoordinatorTest {

    private XianyuAccountMapper accountMapper;
    private AccountRiskGuardService riskGuardService;
    private WebSocketServiceImpl webSocketService;
    private AccountStartupCoordinator coordinator;

    @BeforeEach
    void setUp() {
        accountMapper = mock(XianyuAccountMapper.class);
        riskGuardService = mock(AccountRiskGuardService.class);
        webSocketService = spy(new WebSocketServiceImpl());
        coordinator = new AccountStartupCoordinator();

        ReflectionTestUtils.setField(webSocketService, "riskGuardService", riskGuardService);
        ReflectionTestUtils.setField(coordinator, "accountMapper", accountMapper);
        ReflectionTestUtils.setField(coordinator, "riskGuardService", riskGuardService);
        ReflectionTestUtils.setField(coordinator, "webSocketService", webSocketService);

        when(riskGuardService.isOperationAllowed(anyLong(), anyString())).thenReturn(true);
        doReturn(0L).when(webSocketService).nextStartupDelayMillis();
    }

    @AfterEach
    void tearDown() {
        webSocketService.cleanup();
    }

    @Test
    void staggeredStartupContinuesAfterOneAccountFails() throws Exception {
        stubAccounts(accounts(1L, 2L, 3L));
        List<Long> attempts = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            Long accountId = invocation.getArgument(0);
            attempts.add(accountId);
            if (accountId == 2L) {
                throw new CookieExpiredException("cookie expired");
            }
            return null;
        }).when(webSocketService).startWebSocketInternal(anyLong());

        coordinator.triggerStartAllEnabledAccounts();
        StartupStatusDTO completed = awaitCompleted();

        assertThat(attempts).containsExactly(1L, 2L, 3L);
        assertThat(completed.getStatus()).isEqualTo("completed");
        assertThat(completed.getTotal()).isEqualTo(3);
        assertThat(completed.getProcessed()).isEqualTo(3);
        verify(webSocketService, times(2)).nextStartupDelayMillis();
    }

    @Test
    void repeatedTriggerDuringStartupReturnsCurrentRunWithoutStartingAnother() throws Exception {
        stubAccounts(accounts(11L, 12L, 13L));
        CountDownLatch firstAccountStarted = new CountDownLatch(1);
        CountDownLatch allowStartupToContinue = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            Long accountId = invocation.getArgument(0);
            calls.incrementAndGet();
            if (accountId == 11L) {
                firstAccountStarted.countDown();
                assertThat(allowStartupToContinue.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(webSocketService).startWebSocketInternal(anyLong());

        StartupStatusDTO first = coordinator.triggerStartAllEnabledAccounts();
        assertThat(firstAccountStarted.await(1, TimeUnit.SECONDS)).isTrue();
        StartupStatusDTO duplicate = coordinator.triggerStartAllEnabledAccounts();

        assertThat(duplicate.getStatus()).isEqualTo("starting");
        assertThat(duplicate.getTotal()).isEqualTo(3);
        verify(accountMapper, times(1)).selectList(any());

        allowStartupToContinue.countDown();
        StartupStatusDTO completed = awaitCompleted();
        assertThat(completed.getProcessed()).isEqualTo(3);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void deletionFenceSkipsAccountQueuedForStartupAndContinuesTheBatch() throws Exception {
        stubAccounts(accounts(21L, 22L, 23L));
        CountDownLatch firstAccountStarted = new CountDownLatch(1);
        CountDownLatch allowStartupToContinue = new CountDownLatch(1);
        List<Long> attempts = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            Long accountId = invocation.getArgument(0);
            attempts.add(accountId);
            if (accountId == 21L) {
                firstAccountStarted.countDown();
                assertThat(allowStartupToContinue.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(webSocketService).startWebSocketInternal(anyLong());

        coordinator.triggerStartAllEnabledAccounts();
        assertThat(firstAccountStarted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(webSocketService.beginStopping(22L)).isTrue();
        allowStartupToContinue.countDown();

        StartupStatusDTO completed = awaitCompleted();
        webSocketService.endStopping(22L);

        assertThat(attempts).containsExactly(21L, 23L);
        assertThat(completed.getProcessed()).isEqualTo(3);
    }

    private void stubAccounts(List<XianyuAccount> accounts) {
        when(accountMapper.selectList(any(Wrapper.class))).thenReturn(accounts);
    }

    private StartupStatusDTO awaitCompleted() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        StartupStatusDTO status = coordinator.getStartupStatus();
        while (!"completed".equals(status.getStatus()) && System.nanoTime() < deadline) {
            Thread.sleep(5);
            status = coordinator.getStartupStatus();
        }
        assertThat(status.getStatus()).isEqualTo("completed");
        return status;
    }

    private static List<XianyuAccount> accounts(Long... ids) {
        return java.util.Arrays.stream(ids).map(id -> {
            XianyuAccount account = new XianyuAccount();
            account.setId(id);
            account.setStatus(1);
            account.setAutoConnect(1);
            return account;
        }).toList();
    }
}
