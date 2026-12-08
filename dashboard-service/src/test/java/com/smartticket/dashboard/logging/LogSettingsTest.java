package com.smartticket.dashboard.logging;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** log 的環境變數設定。只啟動空白的應用程式，讓 Spring Boot 依設定重新初始化 Logback。 */
class LogSettingsTest {

    private static final long MB = 1024 * 1024;

    static class EmptyApplication {
    }

    @Test
    void sizeCaps_areConfigurable() {
        try (ConfigurableApplicationContext ignored = start(
                "--app.log.dir=target/test-logs/settings-test",
                "--LOG_GENERAL_MAX_SIZE=20MB", "--LOG_IMPORTANT_MAX_SIZE=5MB")) {
            assertThat(policy("GENERAL_FILE").getMaxSize().getSize()).isEqualTo(20 * MB);
            assertThat(policy("GENERAL_FILE").getSegmentSize()).isEqualTo(2 * MB);
            assertThat(policy("IMPORTANT_FILE").getMaxSize().getSize()).isEqualTo(5 * MB);
            assertThat(policy("IMPORTANT_FILE").getArchiveSizeCap()).isEqualTo(5 * MB - 5 * MB / 10);
        }
    }

    @Test
    void unusableLogDirectory_doesNotStopApplication() throws IOException {
        // 以一般檔案當作上層目錄，任何作業系統與權限下都無法建立
        Path blocker = Files.createDirectories(Path.of("target/test-logs")).resolve("not-a-directory");
        Files.writeString(blocker, "");

        try (ConfigurableApplicationContext context = start("--app.log.dir=" + blocker + "/logs")) {
            assertThat(context.isRunning()).isTrue();
            assertThat(appender("GENERAL_FILE").isStarted()).isFalse();
            assertThat(appender("IMPORTANT_FILE").isStarted()).isFalse();
        } finally {
            // 讓之後的測試回到正常的 log 設定
            start().close();
        }
    }

    @Test
    void filesAreAlwaysInServiceSubdirectory() {
        try (ConfigurableApplicationContext ignored = start("--app.log.dir=target/test-logs/shared-root")) {
            assertThat(Path.of(appender("GENERAL_FILE").getFile()))
                    .isEqualTo(Path.of("target/test-logs/shared-root/dashboard-service/general.log"));
            assertThat(Path.of(appender("IMPORTANT_FILE").getFile()))
                    .isEqualTo(Path.of("target/test-logs/shared-root/dashboard-service/important.log"));
        } finally {
            start().close();
        }
    }

    /**
     * LOG_DIR 未設定、空字串或全空白時使用預設目錄，不可寫到檔案系統根目錄。
     * 只計算路徑、不啟動 appender：啟動會寫入並清理本機真實的預設目錄。
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void blankLogDirectory_usesDefaultUnderTemporaryDirectory(String configured) {
        assertThat(Path.of(resolveLogRoot(configured)))
                .isEqualTo(Path.of(System.getProperty("java.io.tmpdir"), "smart-ticket-logs"));
    }

    @Test
    void configuredLogDirectory_isUsed() {
        assertThat(resolveLogRoot("target/test-logs/custom")).isEqualTo("target/test-logs/custom");
    }

    private static String resolveLogRoot(String configured) {
        LoggerContext context = new LoggerContext();
        if (configured != null) {
            context.putProperty("APP_LOG_DIR", configured);
        }
        LogRootDirectory definer = new LogRootDirectory();
        definer.setContext(context);
        return definer.getPropertyValue();
    }

    /** 正式設定把 app.log.dir 對應到 LOG_DIR，且未設定時為空白（測試另以 properties 覆蓋，這裡直接讀正式檔）。 */
    @Test
    void mainConfiguration_mapsLogDirectoryToEnvironmentVariable() throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("main", new FileSystemResource("src/main/resources/config/application.yml"));

        assertThat(sources).singleElement()
                .satisfies(source -> assertThat(source.getProperty("app.log.dir")).isEqualTo("${LOG_DIR:}"));
    }

    private static ConfigurableApplicationContext start(String... args) {
        // 其他測試已初始化過 Logback 時 Spring Boot 不會重新設定，需先清除
        LoggingSystem.get(LogSettingsTest.class.getClassLoader()).cleanUp();
        return new SpringApplicationBuilder(EmptyApplication.class).web(WebApplicationType.NONE).run(args);
    }

    private static RollingFileAppender<ILoggingEvent> appender(String name) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        return (RollingFileAppender<ILoggingEvent>) context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender(name);
    }

    private static CappedRollingPolicy<ILoggingEvent> policy(String appenderName) {
        return (CappedRollingPolicy<ILoggingEvent>) appender(appenderName).getRollingPolicy();
    }
}
