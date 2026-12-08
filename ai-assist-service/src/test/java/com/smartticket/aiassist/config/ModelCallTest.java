package com.smartticket.aiassist.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.triage.TicketTriageService;
import com.smartticket.aiassist.triage.TriageFailure;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 模型呼叫不重試、讀取逾時生效、框架 log 不寫模型回應與工單內容（architecture.md 4.2、5.1）。
 * 模型是本機假伺服器。刻意不覆寫 {@code spring.ai.retry.max-attempts}，驗證正式設定。
 * 整體逾時設得比讀取逾時長很多，才能分辨是哪一個生效。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "ai.model-http.read-timeout=500ms",
        "ai.triage.timeout=15s"
})
@ExtendWith(OutputCaptureExtension.class)
class ModelCallTest {

    private static final String SECRET = "FAKESECRET";

    private static final List<String> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile int status;
    private static volatile String reply;
    private static volatile long headerDelayMillis;
    private static volatile long bodyDelayMillis;

    private static final String MODEL_URL = startModel();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
    }

    @Autowired
    private TicketTriageService service;

    @BeforeEach
    void reset() {
        MODEL_REQUESTS.clear();
        status = 200;
        reply = "{\"error\":{\"message\":\"" + SECRET + "\"}}";
        headerDelayMillis = 0;
        bodyDelayMillis = 0;
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500, 503})
    void failedCall_isSentOnceAndErrorBodyIsNotLogged(int failureStatus, CapturedOutput output) {
        status = failureStatus;

        assertThat(service.triage("無法連網", "整層樓").failure()).isEqualTo(TriageFailure.CALL_ERROR);

        assertThat(MODEL_REQUESTS).hasSize(1);
        assertThat(output.getAll()).doesNotContain(SECRET, "test-fake-key");
    }

    @Test
    void slowResponse_hitsReadTimeoutAndIsNotRetried() {
        headerDelayMillis = 3000;

        assertReadTimeout();
    }

    @Test
    void stalledResponseBody_hitsReadTimeout() {
        bodyDelayMillis = 3000;

        assertReadTimeout();
    }

    private void assertReadTimeout() {
        long start = System.nanoTime();

        // 整體逾時（15s）未到就失敗，且不是 TIMEOUT：是 HTTP 讀取逾時
        assertThat(service.triage("t", "d").failure()).isEqualTo(TriageFailure.CALL_ERROR);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2500));
        assertThat(MODEL_REQUESTS).hasSize(1);
    }

    @Test
    void responseWithoutChoices_doesNotLogPrompt(CapturedOutput output) {
        reply = "{\"id\":\"x\",\"object\":\"chat.completion\",\"created\":0,\"model\":\"test\",\"choices\":[]}";

        assertThat(service.triage(SECRET + "-title", SECRET + "-description").isSuccess()).isFalse();

        assertThat(output.getAll()).doesNotContain(SECRET);
    }

    private static String startModel() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                MODEL_REQUESTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                sleep(headerDelayMillis);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.flush();
                    sleep(bodyDelayMillis);
                    out.write(bytes);
                }
            });
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable);
                thread.setDaemon(true);
                return thread;
            }));
            server.start();
            return "http://127.0.0.1:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
