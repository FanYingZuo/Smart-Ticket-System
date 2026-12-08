package com.smartticket.aiassist.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import com.smartticket.aiassist.security.TestTokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 以實際的 logback-spring.xml 驗證 log 分層寫檔（architecture.md 4.2）。
 * Spring Boot 在同一個 JVM 不一定重新初始化 Logback，因此 log 檔路徑由使用中的 appender 取得。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.ai.openai.api-key=test-fake-key")
class LogFileTest {

    private static final long MB = 1024 * 1024;

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Test
    void authFailures_areWrittenToBothFilesWithoutToken() throws Exception {
        String badToken = TestTokens.sign(TestTokens.claims().build(), TestTokens.untrustedKey());
        String unauthorized = send("/internal/triage", "Bearer " + badToken, 401);
        String token = TestTokens.valid();
        String forbidden = send("/internal/triage", "Bearer " + token, 403);

        for (String file : new String[] {"general.log", "important.log"}) {
            assertThat(await(file, unauthorized))
                    .contains(" WARN [" + unauthorized + "] ",
                            "POST /internal/triage -> 401 UNAUTHORIZED：Token 無效")
                    .doesNotContain(badToken);
            assertThat(await(file, forbidden))
                    .contains(" WARN [" + forbidden + "] ",
                            "POST /internal/triage -> 403 FORBIDDEN：沒有權限執行此操作")
                    .doesNotContain(token);
        }
    }

    /** 業務角色檢查的 403 走 @RestControllerAdvice，同樣屬重要層。 */
    @Test
    void roleForbiddenFromController_isWrittenToImportantFile() throws Exception {
        String noRole = TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of())).build());

        String id = send("/api/assistant/chat", "Bearer " + noRole, 403);

        assertThat(await("important.log", id)).contains(" WARN [" + id + "] ");
    }

    @Test
    void errorLogs_areImportant_otherClientErrorsAreNot() throws Exception {
        String notFound = send("/ERROR-401-403-IMPORTANT", TestTokens.bearer(), 404);
        await("general.log", notFound);
        String errorId = UUID.randomUUID().toString();
        LoggerFactory.getLogger(LogFileTest.class).error("分層測試 [{}]", errorId);

        await("important.log", errorId);
        assertThat(read("important.log")).doesNotContain(notFound);
    }

    /** 查詢腳本 scripts/find-log.ps1 依此行首格式辨認紀錄與 request id。 */
    @Test
    void recordHeader_matchesFindLogScriptFormat() throws Exception {
        String id = send("/no-such-path", TestTokens.bearer(), 404);

        Pattern header = Pattern.compile("(?m)^\\d{4}-\\d{2}-\\d{2}T[0-9:.]+(Z|[+-][0-9:]+) +WARN \\["
                + id + "\\] ");
        assertThat(await("general.log", id)).containsPattern(header);
        assertThat(Path.of(appender("GENERAL_FILE").getFile()).getParent()).hasFileName("ai-assist-service");
    }

    @Test
    void defaultRetentionAndSizeCaps_matchSpecification() {
        assertPolicy("GENERAL_FILE", "general.log", 30, 500 * MB);
        assertPolicy("IMPORTANT_FILE", "important.log", 180, 200 * MB);
    }

    @SuppressWarnings("unchecked")
    private static RollingFileAppender<ILoggingEvent> appender(String name) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        return (RollingFileAppender<ILoggingEvent>) context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender(name);
    }

    private static void assertPolicy(String appenderName, String fileName, int days, long capBytes) {
        RollingFileAppender<ILoggingEvent> appender = appender(appenderName);
        assertThat(appender.isStarted()).isTrue();
        assertThat(Path.of(appender.getFile())).hasFileName(fileName);
        CappedRollingPolicy<ILoggingEvent> policy =
                (CappedRollingPolicy<ILoggingEvent>) appender.getRollingPolicy();
        assertThat(policy.getMaxHistory()).isEqualTo(days);
        assertThat(policy.getMaxSize().getSize()).isEqualTo(capBytes);
        assertThat(policy.getArchiveSizeCap() + policy.getSegmentSize()).isEqualTo(capBytes);
    }

    private String send(String path, String authorization, int expectedStatus) throws Exception {
        String id = UUID.randomUUID().toString();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", id)
                .header("Authorization", authorization);
        if (!path.equals("/no-such-path") && !path.startsWith("/ERROR")) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"title\":\"t\",\"message\":\"m\"}"));
        }
        assertThat(client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(expectedStatus);
        return id;
    }

    /** 紀錄在回應送出之後才寫入，需要等待。 */
    private static String await(String file, String id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (read(file).contains("[" + id + "]")) {
                Thread.sleep(100);
                return read(file);
            }
            Thread.sleep(20);
        }
        throw new AssertionError("log 檔沒有出現 " + id);
    }

    private static String read(String fileName) {
        String appenderName = fileName.startsWith("general") ? "GENERAL_FILE" : "IMPORTANT_FILE";
        try {
            return Files.readString(Path.of(appender(appenderName).getFile()));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
