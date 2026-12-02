package com.feijimiao.xianyuassistant.service;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class AccountMtopPacerTest {

    @Test
    void reservesSlotsPerAccountAndWaitsOutsideReservationLock() {
        AccountMtopPacer pacer = new AccountMtopPacer();

        assertThat(pacer.acquireSlotAndWait("account-a", AccountMtopPacer.PacingTier.INTERACTIVE)).isZero();
        long queuedWait = pacer.acquireSlotAndWait("account-a", AccountMtopPacer.PacingTier.WS_SEND);
        assertThat(queuedWait).isBetween(2_000L, 3_000L);
        assertThat(pacer.acquireSlotAndWait("account-b", AccountMtopPacer.PacingTier.WS_SEND)).isZero();
    }

    @Test
    void doesNotEvictAccountWhileReservedSlotIsStillWaiting() throws Exception {
        AccountMtopPacer pacer = new AccountMtopPacer();
        pacer.acquireSlotAndWait("account-a", AccountMtopPacer.PacingTier.INTERACTIVE);

        Field schedulesField = AccountMtopPacer.class.getDeclaredField("schedules");
        schedulesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> schedules = (Map<String, Object>) schedulesField.get(pacer);
        Object schedule = schedules.get("account-a");
        Field usersField = schedule.getClass().getDeclaredField("users");
        usersField.setAccessible(true);
        AtomicInteger users = (AtomicInteger) usersField.get(schedule);
        Field lastAccessField = schedule.getClass().getDeclaredField("lastAccessMs");
        lastAccessField.setAccessible(true);

        Thread waitingCaller = new Thread(() -> pacer.acquireSlotAndWait(
                "account-a", AccountMtopPacer.PacingTier.WS_SEND));
        waitingCaller.start();
        long deadline = System.nanoTime() + 1_000_000_000L;
        while (users.get() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(5L);
        }
        assertThat(users.get()).isEqualTo(1);

        lastAccessField.setLong(schedule, 0L);
        pacer.cleanIdleAccounts();
        assertThat(schedules).containsKey("account-a");

        waitingCaller.join(5_000L);
        assertThat(waitingCaller.isAlive()).isFalse();
        assertThat(users.get()).isZero();
    }
}
