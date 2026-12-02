package com.feijimiao.xianyuassistant.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/** Shared in-process lock registry for all delivery entry points. */
public final class OrderDeliveryLockRegistry {
    private static final ConcurrentHashMap<String, LockRef> LOCKS = new ConcurrentHashMap<>();

    private OrderDeliveryLockRegistry() {
    }

    public static LockLease acquire(Long accountId, String orderId) {
        if (accountId == null || orderId == null || orderId.isBlank()) {
            throw new IllegalArgumentException("accountId 和 orderId 不能为空");
        }
        String key = accountId + ":" + orderId;
        LockRef ref = LOCKS.compute(key, (ignored, current) -> {
            LockRef value = current == null ? new LockRef() : current;
            value.references.incrementAndGet();
            return value;
        });
        ref.lock.lock();
        return new LockLease(key, ref);
    }

    private static final class LockRef {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger references = new AtomicInteger();
    }

    public static final class LockLease implements AutoCloseable {
        private final String key;
        private final LockRef ref;
        private boolean closed;

        private LockLease(String key, LockRef ref) {
            this.key = key;
            this.ref = ref;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            ref.lock.unlock();
            LOCKS.computeIfPresent(key, (ignored, current) -> {
                if (current != ref) {
                    return current;
                }
                return ref.references.decrementAndGet() == 0 ? null : ref;
            });
        }
    }
}
