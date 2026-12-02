package com.feijimiao.xianyuassistant.config;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Component
public class PlaywrightManager {

    private volatile Playwright playwright;
    private volatile Browser browser;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean initialized = false;
    @Autowired
    private BrowserFingerprintProvider fingerprintProvider;
    private final ConcurrentHashMap<Long, Semaphore> accountProfileLocks = new ConcurrentHashMap<>();
    private final Semaphore persistentContextSlots = new Semaphore(3, true);

    private static final String BROWSER_CACHE_DIR;

    static {
        String jarDir = getJarDirectory();
        BROWSER_CACHE_DIR = jarDir + File.separator + "ms-playwright";
        System.setProperty("PLAYWRIGHT_BROWSERS_PATH", BROWSER_CACHE_DIR);
        log.info("Playwright浏览器缓存目录: {}", BROWSER_CACHE_DIR);
    }

    private static String getJarDirectory() {
        String userDir = System.getProperty("user.dir", ".");
        try {
            String jarPath = PlaywrightManager.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI().getPath();
            if (jarPath == null || jarPath.isBlank()) {
                log.warn("Playwright运行位置未提供本地文件路径，使用user.dir: {}", userDir);
                return userDir;
            }
            File jarFile = new File(jarPath);
            if (jarFile.isFile()) {
                return jarFile.getParent();
            }
            return jarFile.getAbsolutePath();
        } catch (Exception e) {
            log.warn("无法获取JAR目录，使用user.dir: {}", userDir, e);
            return userDir;
        }
    }

    @PostConstruct
    public void init() {
        log.info("PlaywrightManager初始化，浏览器缓存目录: {}", BROWSER_CACHE_DIR);
    }

    public BrowserContext createContext() {
        lock.lock();
        try {
            ensureBrowserReady();
            Browser.NewContextOptions contextOptions = new Browser.NewContextOptions()
                    .setUserAgent(fingerprintProvider.getUserAgent())
                    .setLocale("zh-CN");
            return installStealth(browser.newContext(contextOptions));
        } catch (Exception e) {
            log.error("创建BrowserContext失败，尝试重建浏览器实例", e);
            try {
                rebuild();
                Browser.NewContextOptions contextOptions = new Browser.NewContextOptions()
                        .setUserAgent(fingerprintProvider.getUserAgent())
                        .setLocale("zh-CN");
                return installStealth(browser.newContext(contextOptions));
            } catch (Exception ex) {
                log.error("重建浏览器后仍然失败", ex);
                throw new RuntimeException("Playwright浏览器不可用", ex);
            }
        } finally {
            lock.unlock();
        }
    }

    public static final class ManagedPersistentContext implements AutoCloseable {
        private final BrowserContext context;
        private final Playwright playwright;
        private final Semaphore globalSlots;
        private final Semaphore accountLock;
        private final AtomicBoolean closed = new AtomicBoolean();

        private ManagedPersistentContext(BrowserContext context, Playwright playwright,
                                         Semaphore globalSlots, Semaphore accountLock) {
            this.context = context;
            this.playwright = playwright;
            this.globalSlots = globalSlots;
            this.accountLock = accountLock;
        }

        public BrowserContext context() {
            return context;
        }

        @Override
        public void close() {
            closeResources(false);
        }

        private void closeAfterContextClosed() {
            closeResources(true);
        }

        private void closeResources(boolean contextAlreadyClosed) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                if (!contextAlreadyClosed) {
                    context.close();
                }
            } catch (Exception e) {
                log.warn("关闭持久化BrowserContext失败", e);
            } finally {
                try {
                    playwright.close();
                } catch (Exception e) {
                    log.warn("关闭持久化Playwright实例失败", e);
                } finally {
                    globalSlots.release();
                    accountLock.release();
                }
            }
        }
    }

    public ManagedPersistentContext openPersistentContextForAccount(Long accountId) {
        Semaphore accountLock = profileLock(accountId);
        acquireProfileLock(accountId, accountLock);
        boolean acquiredGlobalSlot = false;
        boolean ownershipTransferred = false;
        Playwright localPlaywright = null;
        BrowserContext context = null;
        try {
            persistentContextSlots.acquire();
            acquiredGlobalSlot = true;
            Path profileDir = resolveAccountProfileDir(accountId);
            localPlaywright = createPersistentPlaywright();
            BrowserType.LaunchPersistentContextOptions options = new BrowserType.LaunchPersistentContextOptions()
                    .setHeadless(true)
                    .setUserAgent(fingerprintProvider.getUserAgent())
                    .setLocale("zh-CN")
                    .setArgs(List.of("--disable-blink-features=AutomationControlled", "--lang=zh-CN",
                            "--no-sandbox", "--disable-dev-shm-usage"));
            context = localPlaywright.chromium().launchPersistentContext(profileDir, options);
            context = installStealth(context);
            ManagedPersistentContext managed = new ManagedPersistentContext(
                    context, localPlaywright, persistentContextSlots, accountLock);
            ownershipTransferred = true;
            return managed;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待全局持久化浏览器并发许可时被中断", e);
        } catch (Exception e) {
            if (context != null) {
                try {
                    context.close();
                } catch (Exception ignored) {
                }
            }
            if (localPlaywright != null) {
                try {
                    localPlaywright.close();
                } catch (Exception ignored) {
                }
            }
            throw new RuntimeException("创建账号持久化浏览器上下文失败", e);
        } finally {
            if (!ownershipTransferred) {
                if (acquiredGlobalSlot) {
                    persistentContextSlots.release();
                }
                accountLock.release();
            }
        }
    }

    @Deprecated
    public BrowserContext createPersistentContextForAccount(Long accountId) {
        ManagedPersistentContext managed = openPersistentContextForAccount(accountId);
        BrowserContext context = managed.context();
        context.onClose(ignored -> managed.closeAfterContextClosed());
        return context;
    }

    protected Playwright createPersistentPlaywright() {
        return Playwright.create();
    }

    public Path getAccountProfileDirectory(Long accountId) {
        profileLock(accountId);
        try {
            return resolveAccountProfileDir(accountId);
        } catch (Exception e) {
            throw new IllegalArgumentException("账号浏览器目录无效", e);
        }
    }

    public void deleteAccountProfileDirectory(Long accountId) {
        Semaphore accountLock = profileLock(accountId);
        acquireProfileLock(accountId, accountLock);
        try {
            Path configuredRoot = Paths.get(System.getProperty("user.dir"), "dbdata", "browser_profiles")
                    .toAbsolutePath().normalize();
            if (!Files.exists(configuredRoot)) {
                return;
            }
            Path canonicalRoot = configuredRoot.toRealPath();
            Path target = canonicalRoot.resolve("account_" + accountId).normalize();
            if (target.equals(canonicalRoot) || !target.startsWith(canonicalRoot)) {
                throw new SecurityException("账号浏览器目录超出允许根目录");
            }
            if (!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Path canonicalTarget = target.toRealPath();
            if (canonicalTarget.equals(canonicalRoot) || !canonicalTarget.startsWith(canonicalRoot)) {
                throw new SecurityException("账号浏览器目录解析后超出允许根目录");
            }
            Files.walkFileTree(canonicalTarget, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws java.io.IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, java.io.IOException error) throws java.io.IOException {
                    if (error != null) {
                        throw error;
                    }
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
            log.info("已删除账号浏览器Profile: accountId={}", accountId);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("删除账号浏览器Profile失败", e);
        } finally {
            accountLock.release();
        }
    }

    public <T> T withAccountProfileLock(Long accountId, Callable<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("action不能为空");
        }
        Semaphore accountLock = profileLock(accountId);
        acquireProfileLock(accountId, accountLock);
        try {
            return action.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("账号浏览器Profile任务失败", e);
        } finally {
            accountLock.release();
        }
    }

    private Semaphore profileLock(Long accountId) {
        if (accountId == null || accountId <= 0) {
            throw new IllegalArgumentException("accountId必须大于0");
        }
        return accountProfileLocks.computeIfAbsent(accountId, ignored -> new Semaphore(1, true));
    }

    private void acquireProfileLock(Long accountId, Semaphore accountLock) {
        try {
            accountLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待账号浏览器Profile锁时被中断: " + accountId, e);
        }
    }

    private Path resolveAccountProfileDir(Long accountId) throws Exception {
        Path root = Paths.get(System.getProperty("user.dir"), "dbdata", "browser_profiles")
                .toAbsolutePath().normalize();
        Files.createDirectories(root);
        Path canonicalRoot = root.toRealPath();
        Path profile = canonicalRoot.resolve("account_" + accountId).normalize();
        if (!profile.isAbsolute() || !profile.startsWith(canonicalRoot)) {
            throw new SecurityException("账号浏览器目录超出允许根目录");
        }
        Files.createDirectories(profile);
        Path canonicalProfile = profile.toRealPath();
        if (!canonicalProfile.startsWith(canonicalRoot)) {
            throw new SecurityException("账号浏览器目录解析后超出允许根目录");
        }
        return canonicalProfile;
    }

    private BrowserContext installStealth(BrowserContext context) throws Exception {
        try (var input = new ClassPathResource("playwright/stealth.js").getInputStream()) {
            context.addInitScript(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            return context;
        } catch (Exception e) {
            context.close();
            throw e;
        }
    }

    private void ensureBrowserReady() {
        if (browser != null && browser.isConnected()) {
            return;
        }
        log.info("Playwright浏览器未就绪或已断开，开始初始化...");
        doInit();
    }

    private void doInit() {
        try {
            if (this.playwright != null) {
                try {
                    this.playwright.close();
                } catch (Exception ignored) {
                }
            }
            this.playwright = Playwright.create();
            BrowserType.LaunchOptions launchOptions = new BrowserType.LaunchOptions()
                    .setHeadless(true);
            this.browser = this.playwright.chromium().launch(launchOptions);
            this.initialized = true;
            log.info("Playwright浏览器初始化成功");
        } catch (Exception e) {
            log.error("Playwright浏览器初始化失败", e);
            this.initialized = false;
            throw new RuntimeException("Playwright浏览器初始化失败", e);
        }
    }

    private void rebuild() {
        log.info("重建Playwright浏览器实例...");
        closeQuietly();
        doInit();
    }

    private void closeQuietly() {
        try {
            if (browser != null) {
                browser.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (playwright != null) {
                playwright.close();
            }
        } catch (Exception ignored) {
        }
        browser = null;
        playwright = null;
        initialized = false;
    }

    @PreDestroy
    public void destroy() {
        log.info("PlaywrightManager销毁，关闭浏览器资源...");
        lock.lock();
        try {
            closeQuietly();
        } finally {
            lock.unlock();
        }
        log.info("PlaywrightManager已销毁");
    }

    public boolean isInitialized() {
        return initialized && browser != null && browser.isConnected();
    }

    public void cleanTempFiles() {
        try {
            Path tmpDir = Paths.get(System.getProperty("java.io.tmpdir"));
            long now = System.currentTimeMillis();
            long thresholdMs = TimeUnit.HOURS.toMillis(1);
            long[] deletedCount = {0};
            long[] deletedSize = {0};

            Files.list(tmpDir)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("playwright") || name.contains("chromium")
                                || name.startsWith("core.") || name.endsWith(".pipe")
                                || name.endsWith(".sock");
                    })
                    .forEach(path -> {
                        try {
                            File file = path.toFile();
                            if (file.isDirectory()) {
                                long dirSize = deleteDirectory(file);
                                deletedCount[0]++;
                                deletedSize[0] += dirSize;
                            } else {
                                long fileAge = now - file.lastModified();
                                if (fileAge > thresholdMs) {
                                    long fileSize = file.length();
                                    if (file.delete()) {
                                        deletedCount[0]++;
                                        deletedSize[0] += fileSize;
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    });

            if (deletedCount[0] > 0) {
                log.info("清理Playwright临时文件: {}个文件, 释放空间: {}KB",
                        deletedCount[0], deletedSize[0] / 1024);
            }
        } catch (Exception e) {
            log.warn("清理Playwright临时文件失败", e);
        }
    }

    private long deleteDirectory(File directory) {
        long totalSize = 0;
        File[] files = directory.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory()) {
                    totalSize += deleteDirectory(file);
                } else {
                    totalSize += file.length();
                    file.delete();
                }
            }
        }
        directory.delete();
        return totalSize;
    }
}
