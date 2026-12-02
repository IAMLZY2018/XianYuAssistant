package com.feijimiao.xianyuassistant.config;

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlaywrightManagerConcurrencyTest {

    @TempDir
    Path tempDir;

    @Test
    void serializesSameProfileAndCloseIsIdempotentInResourceOrder() throws Exception {
        withTemporaryUserDir(() -> {
            MockPlaywrightManager manager = managerWithContexts(2);
            PlaywrightManager.ManagedPersistentContext first = manager.openPersistentContextForAccount(101L);
            Playwright firstPlaywright = manager.createdPlaywrights.peek();
            BrowserContext firstContext = manager.createdContexts.peek();

            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                CountDownLatch started = new CountDownLatch(1);
                Future<PlaywrightManager.ManagedPersistentContext> queued = executor.submit(() -> {
                    started.countDown();
                    return manager.openPersistentContextForAccount(101L);
                });
                assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
                Thread.sleep(120);
                assertThat(queued.isDone()).isFalse();

                first.close();
                first.close();
                PlaywrightManager.ManagedPersistentContext second = queued.get(2, TimeUnit.SECONDS);
                second.close();

                var order = inOrder(firstContext, firstPlaywright);
                order.verify(firstContext, times(1)).close();
                order.verify(firstPlaywright, times(1)).close();
            } finally {
                executor.shutdownNow();
            }
        });
    }

    @Test
    void allowsDifferentProfilesUntilTheGlobalThreeContextLimit() throws Exception {
        withTemporaryUserDir(() -> {
            MockPlaywrightManager manager = managerWithContexts(4);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            PlaywrightManager.ManagedPersistentContext first = null;
            PlaywrightManager.ManagedPersistentContext second = null;
            PlaywrightManager.ManagedPersistentContext third = null;
            try {
                first = manager.openPersistentContextForAccount(201L);
                second = manager.openPersistentContextForAccount(202L);
                third = manager.openPersistentContextForAccount(203L);
                assertThat(manager.createdThreads).hasSize(3);

                CountDownLatch started = new CountDownLatch(1);
                Future<PlaywrightManager.ManagedPersistentContext> fourth = executor.submit(() -> {
                    started.countDown();
                    return manager.openPersistentContextForAccount(204L);
                });
                assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
                Thread.sleep(120);
                assertThat(fourth.isDone()).isFalse();

                first.close();
                PlaywrightManager.ManagedPersistentContext fourthContext = fourth.get(2, TimeUnit.SECONDS);
                fourthContext.close();
            } finally {
                if (first != null) first.close();
                if (second != null) second.close();
                if (third != null) third.close();
                executor.shutdownNow();
            }
        });
    }

    @Test
    void failedStealthSetupClosesResourcesAndReturnsBothLocks() throws Exception {
        withTemporaryUserDir(() -> {
            MockPlaywrightManager manager = managerWithContexts(2);
            BrowserContext context = manager.contextsToReturn.peek().context();
            Playwright playwright = manager.contextsToReturn.peek().playwright();
            doThrow(new IllegalStateException("injected failure")).when(context).addInitScript(any(String.class));
            try {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> manager.openPersistentContextForAccount(301L))
                        .isInstanceOf(RuntimeException.class);
                verify(context, atLeastOnce()).close();
                verify(playwright, times(1)).close();

                PlaywrightManager.ManagedPersistentContext next = manager.openPersistentContextForAccount(301L);
                next.close();
            } finally {
                // openPersistentContextForAccount releases resources on both failure and success paths.
            }
        });
    }

    private MockPlaywrightManager managerWithContexts(int count) {
        MockPlaywrightManager manager = new MockPlaywrightManager();
        ReflectionTestUtils.setField(manager, "fingerprintProvider", new BrowserFingerprintProvider());
        for (int i = 0; i < count; i++) {
            Playwright playwright = mock(Playwright.class);
            BrowserType browserType = mock(BrowserType.class);
            BrowserContext context = mock(BrowserContext.class);
            when(playwright.chromium()).thenReturn(browserType);
            when(browserType.launchPersistentContext(any(Path.class), any(BrowserType.LaunchPersistentContextOptions.class)))
                    .thenReturn(context);
            manager.contextsToReturn.add(new MockHandles(playwright, context));
        }
        return manager;
    }

    private void withTemporaryUserDir(ThrowingRunnable runnable) throws Exception {
        String previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", tempDir.toString());
        try {
            runnable.run();
        } finally {
            if (previousUserDir == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previousUserDir);
            }
        }
    }

    private record MockHandles(Playwright playwright, BrowserContext context) {}

    private static final class MockPlaywrightManager extends PlaywrightManager {
        private final Queue<MockHandles> contextsToReturn = new ArrayDeque<>();
        private final Queue<Playwright> createdPlaywrights = new ArrayDeque<>();
        private final Queue<BrowserContext> createdContexts = new ArrayDeque<>();
        private final Queue<Thread> createdThreads = new ArrayDeque<>();

        @Override
        protected Playwright createPersistentPlaywright() {
            MockHandles handles = contextsToReturn.remove();
            createdPlaywrights.add(handles.playwright());
            createdContexts.add(handles.context());
            createdThreads.add(Thread.currentThread());
            return handles.playwright();
        }

    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
