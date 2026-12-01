package com.smartticket.ticket.logging;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import com.smartticket.ticket.security.TestTokens;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 以實際的 logback-spring.xml 驗證 log 分層寫檔（architecture.md 4.2）。
 * Spring Boot 在同一個 JVM 不一定重新初始化 Logback，因此 log 檔路徑由使用中的 appender 取得。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({LogFileTest.TestController.class, LogFileTest.AuthFilterConfig.class})
class LogFileTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final long MB = 1024 * 1024;
    private static final String SECRET = "FAKESECRET";

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TicketRepository ticketRepository;

    @Test
    void errorsAndAuthFailures_areWrittenToBothFiles() throws Exception {
        String unauthorized = send("/test/auth/unauthorized", 401);
        String forbidden = send("/test/auth/forbidden", 403);
        String boom = send("/test/boom", 500);
        String errorLog = send("/test/log-error", 200);

        for (String id : new String[] {unauthorized, forbidden, boom, errorLog}) {
            await(() -> read("general.log"), id);
            await(() -> read("important.log"), id);
        }
        assertThat(read("important.log"))
                .contains(" WARN [" + unauthorized + "] ", "GET /test/auth/unauthorized -> 401：未通過身分驗證")
                .contains(" WARN [" + forbidden + "] ", "GET /test/auth/forbidden -> 403：權限不足")
                .contains(" ERROR [" + errorLog + "] ")
                .doesNotContain(SECRET);
    }

    @Test
    void serverErrorStack_isWrittenToBothFiles() throws Exception {
        String id = send("/test/boom", 500);

        for (String file : new String[] {"general.log", "important.log"}) {
            String log = await(() -> read(file), id);
            String record = log.substring(log.indexOf("[" + id + "]"));
            assertThat(record)
                    .contains("GET /test/boom -> 500：伺服器內部錯誤；例外類型 java.lang.IllegalStateException")
                    .contains("\tat " + TestController.class.getName() + ".boom(LogFileTest.java:");
            assertThat(log).doesNotContain(SECRET);
        }
    }

    /** 路徑是使用者可控的文字，不得影響分層。 */
    @Test
    void otherClientErrorsAndInfo_areWrittenToGeneralFileOnly() throws Exception {
        String notFound = send("/ERROR-401-403-IMPORTANT", 404);
        String badRequest = send("/test/bad-request", 400);
        String info = send("/test/log-info", 200);
        // 以一筆重要紀錄作為界線：它出現在重要檔時，前面的紀錄若會寫入也已寫入
        String boundary = send("/test/auth/forbidden", 403);

        for (String id : new String[] {notFound, badRequest, info}) {
            await(() -> read("general.log"), id);
        }
        await(() -> read("important.log"), boundary);
        assertThat(read("important.log")).doesNotContain(notFound, badRequest, info);
    }

    @Test
    void defaultRetentionAndSizeCaps_matchSpecification() {
        assertPolicy("GENERAL_FILE", "general.log", 30, 500 * MB);
        assertPolicy("IMPORTANT_FILE", "important.log", 180, 200 * MB);
    }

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
        // 舊檔與使用中檔案的額度合計等於總上限
        assertThat(policy.getSegmentSize()).isEqualTo(10 * MB);
        assertThat(policy.getArchiveSizeCap() + policy.getSegmentSize()).isEqualTo(capBytes);
    }

    /** 業務權限回的 403（經 @RestControllerAdvice，不是上面模擬的 filter）：兩層都寫入，且不含 Token。 */
    @Test
    void permissionForbiddenResponse_isWrittenToBothFilesWithoutToken() throws Exception {
        Ticket ticket = new Ticket();
        ticket.setTitle("權限 log 測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setStatus(TicketStatus.ASSIGNED);
        ticket.setRequesterId("someone-else");
        Long ticketId = ticketRepository.save(ticket).getId();
        String token = TestTokens.valid();
        String path = "/api/tickets/" + ticketId + "/transition";
        String id = UUID.randomUUID().toString();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", id)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"toStatus\":\"PENDING\"}"))
                .build();

        assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);

        for (String file : new String[] {"general.log", "important.log"}) {
            assertThat(await(() -> read(file), id))
                    .contains(" WARN [" + id + "] ", "PUT " + path + " -> 403 FORBIDDEN：沒有權限操作此工單")
                    .doesNotContain(token);
        }
    }

    /** 實際驗證層回的 401（不是上面模擬的 filter）：兩層都寫入，且不含 Token。 */
    @Test
    void realUnauthorizedResponse_isWrittenToBothFilesWithoutToken() throws Exception {
        String token = TestTokens.sign(TestTokens.claims().build(), TestTokens.untrustedKey());
        String id = send("/api/probe", 401, "Bearer " + token);

        for (String file : new String[] {"general.log", "important.log"}) {
            assertThat(await(() -> read(file), id))
                    .contains(" WARN [" + id + "] ", "GET /api/probe -> 401 UNAUTHORIZED：Token 無效")
                    .doesNotContain(token);
        }
    }

    private String send(String path, int expectedStatus) throws Exception {
        return send(path, expectedStatus, TestTokens.bearer());
    }

    private String send(String path, int expectedStatus, String authorization) throws Exception {
        String id = UUID.randomUUID().toString();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", id)
                .header("Authorization", authorization)
                .build();
        assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(expectedStatus);
        return id;
    }

    /** 紀錄在回應送出之後才寫入，需要等待。 */
    private static String await(Supplier<String> content, String text) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            String log = content.get();
            if (log.contains("[" + text + "]")) {
                Thread.sleep(100);
                return content.get();
            }
            Thread.sleep(20);
        }
        throw new AssertionError("log 檔沒有出現 " + text);
    }

    private static String read(String fileName) {
        String appenderName = fileName.startsWith("general") ? "GENERAL_FILE" : "IMPORTANT_FILE";
        try {
            return Files.readString(Path.of(appender(appenderName).getFile()));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @RestController
    static class TestController {

        private static final Logger LOG = LoggerFactory.getLogger(TestController.class);

        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("password=" + SECRET);
        }

        @GetMapping("/test/bad-request")
        void badRequest(HttpServletResponse response) throws IOException {
            response.sendError(400);
        }

        @GetMapping("/test/log-info")
        String logInfo() {
            LOG.info("一般資訊");
            return "ok";
        }

        @GetMapping("/test/log-error")
        String logError() {
            LOG.error("非請求錯誤紀錄路徑的 ERROR");
            return "ok";
        }
    }

    /** 模擬驗證層：不經 DispatcherServlet 直接回應。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class AuthFilterConfig {

        @Bean
        FilterRegistrationBean<Filter> logTestAuthFilter() {
            Filter filter = (request, response, chain) -> {
                String path = ((HttpServletRequest) request).getRequestURI();
                HttpServletResponse http = (HttpServletResponse) response;
                if (path.endsWith("/unauthorized")) {
                    http.sendError(401);
                } else if (path.endsWith("/forbidden")) {
                    http.setStatus(403);
                } else {
                    chain.doFilter(request, response);
                }
            };
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
            registration.addUrlPatterns("/test/auth/*");
            return registration;
        }
    }
}
