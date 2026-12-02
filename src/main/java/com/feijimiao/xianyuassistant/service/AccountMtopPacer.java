package com.feijimiao.xianyuassistant.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Component
public class AccountMtopPacer {

    public enum PacingTier {
        INTERACTIVE(2_000L, 1_000L),
        BACKGROUND(5_000L, 1_000L),
        WS_SEND(600L, 400L);

        private final long intervalMs;
        private final long jitterMs;

        PacingTier(long intervalMs, long jitterMs) {
            this.intervalMs = intervalMs;
            this.jitterMs = jitterMs;
        }
    }

    private static final long IDLE_EXPIRY_MS = TimeUnit.MINUTES.toMillis(10);
    private static final long SLOW_WAIT_MS = TimeUnit.SECONDS.toMillis(10);
    private final ConcurrentHashMap<String, AccountSchedule> schedules = new ConcurrentHashMap<>();

    public long acquireSlotAndWait(String accountKey, PacingTier tier) {
        if (accountKey == null || accountKey.isBlank() || tier == null) {
            throw new IllegalArgumentException("账号标识和节流档位不能为空");
        }
        AccountSchedule schedule = schedules.compute(accountKey, (ignored, current) -> {
            AccountSchedule value = current == null ? new AccountSchedule() : current;
            value.users.incrementAndGet();
            return value;
        });
        long waitMs;
        try {
            schedule.lock.lock();
            try {
                long now = System.currentTimeMillis();
                long slot = Math.max(now, schedule.nextSlotMs);
                waitMs = slot - now;
                long jitter = ThreadLocalRandom.current().nextLong(tier.jitterMs + 1);
                schedule.nextSlotMs = slot + tier.intervalMs + jitter;
                schedule.lastAccessMs = now;
            } finally {
                schedule.lock.unlock();
            }
            if (waitMs > SLOW_WAIT_MS) {
                log.warn("账号节拍器排队较久: accountKey={}, waitMs={}, tier={}", accountKey, waitMs, tier);
            }
            if (waitMs > 0) {
                Thread.sleep(waitMs);
            }
            return waitMs;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("账号节拍器等待被中断", e);
        } finally {
            schedule.lastAccessMs = System.currentTimeMillis();
            schedule.users.decrementAndGet();
        }
    }

    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void cleanIdleAccounts() {
        long cutoff = System.currentTimeMillis() - IDLE_EXPIRY_MS;
        schedules.forEach((key, schedule) -> schedules.computeIfPresent(key, (ignored, current) -> {
            if (current == schedule && current.users.get() == 0 && current.lock.tryLock()) {
                try {
                    if (current.users.get() == 0 && current.lastAccessMs < cutoff) {
                        return null;
                    }
                } finally {
                    current.lock.unlock();
                }
            }
            return current;
        }));
    }

    private static final class AccountSchedule {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger users = new AtomicInteger();
        private long nextSlotMs;
        private volatile long lastAccessMs;
    }
}
