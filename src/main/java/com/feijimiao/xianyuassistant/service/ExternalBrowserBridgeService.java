package com.feijimiao.xianyuassistant.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.feijimiao.xianyuassistant.config.BrowserFingerprintProvider;
import com.feijimiao.xianyuassistant.config.PlaywrightManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Slf4j
@Service
public class ExternalBrowserBridgeService {
    private static final long MAX_TIMEOUT_SECONDS = 45L;
    private static final Pattern EXECUTABLE_NAME = Pattern.compile("[A-Za-z0-9._+-]+");
    private static final Pattern SAFE_ABSOLUTE_PATH = Pattern.compile("[A-Za-z0-9_./+-]+");

    @Autowired
    private SysSettingService sysSettingService;
    @Autowired
    private PlaywrightManager playwrightManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ProcessFactory processFactory = command -> new ProcessBuilder(command).start();

    public boolean isEnabled() {
        try {
            return "1".equals(sysSettingService.getSettingValue("external_browser_bridge_enabled"));
        } catch (Exception e) {
            log.warn("读取外置浏览器桥接开关失败，继续使用 Java 浏览器", e);
            return false;
        }
    }

    public BridgeCookieResult refreshCookieViaPatchright(Long accountId, String currentCookie,
                                                          Path profileDir, long timeoutSeconds) {
        if (!isEnabled()) {
            return BridgeCookieResult.failure("DISABLED", "外置浏览器桥接未启用");
        }
        if (accountId == null || accountId <= 0 || currentCookie == null || currentCookie.isBlank()) {
            return BridgeCookieResult.failure("INVALID_INPUT", "账号或 Cookie 输入无效");
        }
        Path safeProfile;
        try {
            safeProfile = validateProfilePath(accountId, profileDir);
        } catch (Exception e) {
            return BridgeCookieResult.failure("INVALID_PROFILE", "账号浏览器目录无效");
        }
        long timeout = timeoutSeconds <= 0 ? MAX_TIMEOUT_SECONDS : Math.min(timeoutSeconds, MAX_TIMEOUT_SECONDS);
        return playwrightManager.withAccountProfileLock(accountId,
                () -> runBridge(accountId, currentCookie, safeProfile, timeout));
    }

    private BridgeCookieResult runBridge(Long accountId, String currentCookie, Path profileDir, long timeoutSeconds) {
        Process process = null;
        ExecutorService streamExecutor = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "patchright-bridge-stream");
            thread.setDaemon(true);
            return thread;
        });
        try {
            Path scriptPath = resolveScriptPath();
            String pythonBin = validatedPythonBinary();
            process = processFactory.start(List.of(pythonBin, scriptPath.toString()));
            Process runningProcess = process;
            Future<String> stdout = streamExecutor.submit(() -> new String(
                    runningProcess.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            streamExecutor.submit(() -> runningProcess.getErrorStream().transferTo(java.io.OutputStream.nullOutputStream()));

            Map<String, Object> request = new LinkedHashMap<>();
            request.put("action", "refresh_cookie");
            request.put("account_id", accountId);
            request.put("profile_dir", profileDir.toString());
            request.put("cookie_text", currentCookie);
            request.put("user_agent", BrowserFingerprintProvider.userAgent());
            try (OutputStream stdin = process.getOutputStream()) {
                objectMapper.writeValue(stdin, request);
            }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                destroyTree(process);
                return BridgeCookieResult.failure("TIMEOUT", "外置浏览器刷新超过超时限制");
            }
            String responseText = stdout.get(5, TimeUnit.SECONDS);
            if (process.exitValue() != 0) {
                return BridgeCookieResult.failure("PROCESS_FAILED", "外置浏览器进程执行失败");
            }
            JsonNode response = objectMapper.readTree(responseText);
            if (!response.path("success").asBoolean(false)) {
                String errorCode = safeResponseField(response, "error_code");
                String message = safeResponseField(response, "message");
                return BridgeCookieResult.failure(errorCode == null ? "BRIDGE_FAILED" : errorCode,
                        message == null ? "外置浏览器刷新失败" : message);
            }
            String refreshedCookie = safeResponseField(response, "cookie_text");
            if (refreshedCookie == null || refreshedCookie.isBlank()) {
                return BridgeCookieResult.failure("EMPTY_COOKIE", "外置浏览器未返回 Cookie");
            }
            return BridgeCookieResult.success(refreshedCookie);
        } catch (Exception e) {
            if (process != null && process.isAlive()) {
                destroyTree(process);
            }
            log.warn("【账号{}】外置浏览器桥接失败，回退 Java Playwright", accountId, e);
            return BridgeCookieResult.failure("BRIDGE_ERROR", "外置浏览器桥接调用失败");
        } finally {
            streamExecutor.shutdownNow();
        }
    }

    private Path resolveScriptPath() throws IOException {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path script = root.resolve("scripts/patchright_solver.py").normalize();
        if (!script.startsWith(root) || !Files.isRegularFile(script)) {
            throw new IOException("Patchright 脚本不存在或路径无效");
        }
        return script;
    }

    private String validatedPythonBinary() {
        String configured = sysSettingService.getSettingValue("external_browser_python_bin");
        String binary = configured == null || configured.isBlank() ? "python3" : configured.trim();
        Path path = Path.of(binary);
        if (path.isAbsolute()) {
            if (!SAFE_ABSOLUTE_PATH.matcher(binary).matches() || binary.contains("..")) {
                throw new IllegalArgumentException("Python 可执行文件路径不符合白名单");
            }
            return path.normalize().toString();
        }
        if (binary.contains("/") || !EXECUTABLE_NAME.matcher(binary).matches()) {
            throw new IllegalArgumentException("Python 可执行文件名不符合白名单");
        }
        return binary;
    }

    private Path validateProfilePath(Long accountId, Path profileDir) {
        if (profileDir == null || !profileDir.isAbsolute()) {
            throw new IllegalArgumentException("Profile 必须使用绝对路径");
        }
        Path expected = playwrightManager.getAccountProfileDirectory(accountId).toAbsolutePath().normalize();
        Path supplied = profileDir.toAbsolutePath().normalize();
        if (!expected.equals(supplied) || !supplied.startsWith(expected.getParent())) {
            throw new SecurityException("Profile 路径不匹配账号目录");
        }
        return expected;
    }

    private String safeResponseField(JsonNode response, String field) {
        JsonNode value = response.get(field);
        if (value == null || value.isNull() || !value.isTextual()) {
            return null;
        }
        String text = value.asText();
        return text.length() <= 1000 ? text : text.substring(0, 1000);
    }

    private void destroyTree(Process process) {
        try {
            process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {
        }
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @FunctionalInterface
    interface ProcessFactory {
        Process start(List<String> command) throws IOException;
    }

    public static final class BridgeCookieResult {
        private final boolean success;
        private final String cookieText;
        private final String errorCode;
        private final String message;

        private BridgeCookieResult(boolean success, String cookieText, String errorCode, String message) {
            this.success = success;
            this.cookieText = cookieText;
            this.errorCode = errorCode;
            this.message = message;
        }

        public static BridgeCookieResult success(String cookieText) {
            return new BridgeCookieResult(true, cookieText, null, null);
        }

        public static BridgeCookieResult failure(String errorCode, String message) {
            return new BridgeCookieResult(false, null, errorCode, message);
        }

        public boolean isSuccess() { return success; }
        public String getCookieText() { return cookieText; }
        public String getErrorCode() { return errorCode; }
        public String getMessage() { return message; }
    }
}
