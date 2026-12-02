package com.feijimiao.xianyuassistant.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.feijimiao.xianyuassistant.config.PlaywrightManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExternalBrowserBridgeServiceTest {

    @Mock private SysSettingService settings;
    @Mock private PlaywrightManager playwrightManager;

    @Test
    void disabledBridgeDoesNotStartAProcess() {
        ExternalBrowserBridgeService service = createService();
        when(settings.getSettingValue("external_browser_bridge_enabled")).thenReturn("0");
        AtomicReference<List<String>> startedCommand = new AtomicReference<>();
        setFactory(service, command -> {
            startedCommand.set(command);
            return new FakeProcess("{}", true);
        });

        var result = service.refreshCookieViaPatchright(1L, "secret-cookie", Path.of("/tmp/profile"), 45);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("DISABLED");
        assertThat(startedCommand.get()).isNull();
    }

    @Test
    void passesCookieOnlyOnStdinAndParsesSuccessfulJson() throws Exception {
        ExternalBrowserBridgeService service = createService();
        when(settings.getSettingValue("external_browser_bridge_enabled")).thenReturn("1");
        when(settings.getSettingValue("external_browser_python_bin")).thenReturn(null);
        Path profile = Path.of(System.getProperty("java.io.tmpdir"), "browser_profiles", "account_8").toAbsolutePath();
        when(playwrightManager.getAccountProfileDirectory(8L)).thenReturn(profile);
        doAnswer(invocation -> ((Callable<?>) invocation.getArgument(1)).call())
                .when(playwrightManager).withAccountProfileLock(eq(8L), any(Callable.class));

        String cookie = "unb=private-value; _m_h5_tk=refresh-token";
        FakeProcess process = new FakeProcess(
                "{\"success\":true,\"cookie_text\":\"unb=private-value; _m_h5_tk=new-token-value\"}", true);
        AtomicReference<List<String>> startedCommand = new AtomicReference<>();
        setFactory(service, command -> {
            startedCommand.set(command);
            return process;
        });

        var result = service.refreshCookieViaPatchright(8L, cookie, profile, 45);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getCookieText()).contains("new-token-value");
        assertThat(startedCommand.get()).doesNotContain(cookie);
        assertThat(startedCommand.get()).contains("python3");
        JsonNode stdin = new ObjectMapper().readTree(process.stdin.toByteArray());
        assertThat(stdin.path("cookie_text").asText()).isEqualTo(cookie);
        verify(playwrightManager).withAccountProfileLock(eq(8L), any(Callable.class));
    }

    @Test
    void timeoutKillsExternalProcess() {
        ExternalBrowserBridgeService service = createService();
        when(settings.getSettingValue("external_browser_bridge_enabled")).thenReturn("1");
        when(settings.getSettingValue("external_browser_python_bin")).thenReturn("python3");
        Path profile = Path.of(System.getProperty("java.io.tmpdir"), "browser_profiles", "account_9").toAbsolutePath();
        when(playwrightManager.getAccountProfileDirectory(9L)).thenReturn(profile);
        doAnswer(invocation -> ((Callable<?>) invocation.getArgument(1)).call())
                .when(playwrightManager).withAccountProfileLock(eq(9L), any(Callable.class));
        FakeProcess process = new FakeProcess("", false);
        setFactory(service, command -> process);

        var result = service.refreshCookieViaPatchright(9L, "private-cookie-value", profile, 1);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("TIMEOUT");
        assertThat(process.destroyed).isTrue();
    }

    private ExternalBrowserBridgeService createService() {
        ExternalBrowserBridgeService service = new ExternalBrowserBridgeService();
        ReflectionTestUtils.setField(service, "sysSettingService", settings);
        ReflectionTestUtils.setField(service, "playwrightManager", playwrightManager);
        return service;
    }

    private void setFactory(ExternalBrowserBridgeService service,
                            ExternalBrowserBridgeService.ProcessFactory processFactory) {
        ReflectionTestUtils.setField(service, "processFactory", processFactory);
    }

    private static final class FakeProcess extends Process {
        private final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        private final InputStream stdout;
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private volatile boolean alive;
        private volatile boolean destroyed;

        private FakeProcess(String stdout, boolean complete) {
            this.stdout = new ByteArrayInputStream(stdout.getBytes(StandardCharsets.UTF_8));
            this.alive = !complete;
        }

        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return stderr; }
        @Override public int waitFor() { alive = false; return 0; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return !alive; }
        @Override public int exitValue() { return alive ? 1 : 0; }
        @Override public void destroy() { destroyForcibly(); }
        @Override public Process destroyForcibly() { destroyed = true; alive = false; return this; }
        @Override public boolean isAlive() { return alive; }
    }
}
