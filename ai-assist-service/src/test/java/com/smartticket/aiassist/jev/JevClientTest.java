package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Jev 呼叫的 HTTP 行為（architecture.md 5.2）：以本機假伺服器替代，不需要金鑰、不呼叫真實 Jev。
 * 金鑰只用於測試的假值。
 */
class JevClientTest {

    /** 假金鑰，只出現在測試中。 */
    private static final String FAKE_KEY = "test-fake-key";

    private HttpServer server;
    private ExecutorService executor;
    private volatile int status;
    private volatile long delayMillis;
    private final AtomicReference<String> seenAuthorization = new AtomicReference<>();
    private final AtomicReference<String> seenContentType = new AtomicReference<>();
    private final AtomicReference<String> seenMethod = new AtomicReference<>();
    private final AtomicReference<String> seenBody = new AtomicReference<>();
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        status = 200;
        delayMillis = 0;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/v1/systemone", exchange -> {
            seenMethod.set(exchange.getRequestMethod());
            seenAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            seenContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            seenBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (delayMillis > 0) {
                sleep(delayMillis);
            }
            if (status == 302) {
                exchange.getResponseHeaders().add("Location", baseUrl + "/elsewhere");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            byte[] body = "{\"answers\":{}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        executor.shutdownNow();
    }

    private JevClient client(Duration timeout) {
        return client(baseUrl + "/v1/systemone", timeout);
    }

    private JevClient client(String url, Duration timeout) {
        return new JevClient(new JevProperties(FAKE_KEY, url, timeout, 0.7, "jev-latest"), new ObjectMapper());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void call_postsJsonWithBearerKey_andReturnsBody() {
        byte[] body = client(Duration.ofSeconds(5)).call(Map.of("model", "jev-latest"));

        assertThat(new String(body, StandardCharsets.UTF_8)).contains("answers");
        assertThat(seenMethod.get()).isEqualTo("POST");
        assertThat(seenAuthorization.get()).isEqualTo("Bearer " + FAKE_KEY);
        assertThat(seenContentType.get()).startsWith("application/json");
        assertThat(seenBody.get()).contains("\"model\":\"jev-latest\"");
    }

    @Test
    void call_non2xxStatus_isUpstreamError() {
        status = 500;

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).call(Map.of()))
                .isInstanceOfSatisfying(JevCallException.class,
                        ex -> assertThat(ex.failureType()).isEqualTo(JevFailureType.UPSTREAM_ERROR));
    }

    /** 不跟隨 redirect：302 視為錯誤，金鑰不會被帶到別處。 */
    @Test
    void call_redirect_isNotFollowed_andIsUpstreamError() {
        status = 302;

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).call(Map.of()))
                .isInstanceOfSatisfying(JevCallException.class,
                        ex -> assertThat(ex.failureType()).isEqualTo(JevFailureType.UPSTREAM_ERROR));
    }

    @Test
    void call_slowResponse_isTimeout() {
        delayMillis = 3_000;

        assertThatThrownBy(() -> client(Duration.ofMillis(300)).call(Map.of()))
                .isInstanceOfSatisfying(JevCallException.class,
                        ex -> assertThat(ex.failureType()).isEqualTo(JevFailureType.TIMEOUT));
    }

    @Test
    void call_connectionRefused_isCallError() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            closedPort = socket.getLocalPort();
        }

        assertThatThrownBy(() -> client("http://127.0.0.1:" + closedPort + "/v1/systemone", Duration.ofSeconds(5))
                .call(Map.of()))
                .isInstanceOfSatisfying(JevCallException.class,
                        ex -> assertThat(ex.failureType()).isEqualTo(JevFailureType.CALL_ERROR));
    }

    @Test
    void call_malformedUrl_isCallError() {
        assertThatThrownBy(() -> client("http://[bad", Duration.ofSeconds(5)).call(Map.of()))
                .isInstanceOfSatisfying(JevCallException.class,
                        ex -> assertThat(ex.failureType()).isEqualTo(JevFailureType.CALL_ERROR));
    }

    @Test
    void failureMessages_doNotContainKey() {
        status = 500;

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).call(Map.of()))
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(FAKE_KEY));
    }
}
