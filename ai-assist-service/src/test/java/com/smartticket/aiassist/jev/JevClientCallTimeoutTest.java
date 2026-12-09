package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Jev 呼叫的逾時由呼叫端指定（architecture.md 5.4）：問答用 ask-timeout、(b) 用 timeout，同一個客戶端兩種都支援。
 * 假伺服器卡住直到測試結束，逾時不靠固定睡眠決定成敗；「確實用的是指定值」以經過時間的寬鬆上限證明。
 */
class JevClientCallTimeoutTest {

    private static final String FAKE_KEY = "test-fake-key";
    /** 若誤用了很長的那個逾時（60 秒），測試會遠超過這個上限。 */
    private static final Duration LOOSE_UPPER_BOUND = Duration.ofSeconds(20);

    private FakeJevServer jev;

    @BeforeEach
    void startServer() {
        jev = FakeJevServer.start();
        jev.respond(200, "{\"answers\":{}}");
    }

    @AfterEach
    void stopServer() {
        jev.close();
    }

    private JevClient client(Duration timeout, Duration askTimeout) {
        return new JevClient(new JevProperties(FAKE_KEY, jev.url(), timeout, askTimeout, 0.7, "jev-latest"),
                new ObjectMapper());
    }

    private static void assertFailure(Runnable call, JevFailureType expected) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(JevCallException.class,
                ex -> assertThat(ex.failureType()).isEqualTo(expected));
    }

    @Test
    void explicitTimeout_isUsed_insteadOfTheConfiguredLongOnes() {
        // 預設逾時都是 60 秒；指定 300 毫秒時必須在 300 毫秒左右放棄，而不是等 60 秒
        JevClient client = client(Duration.ofSeconds(60), Duration.ofSeconds(60));
        jev.blockRequests();

        long start = System.nanoTime();
        assertFailure(() -> client.call(Map.of("model", "m"), Duration.ofMillis(300)), JevFailureType.TIMEOUT);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(jev.awaitRequests(1, 5_000)).isTrue();
        assertThat(jev.requestCount()).isEqualTo(1);
        assertThat(elapsed).isLessThan(LOOSE_UPPER_BOUND);
    }

    @Test
    void oneArgumentCall_stillUsesTheBTimeout_notTheAskTimeout() {
        // (b) 用 timeout（300 毫秒）；ask-timeout 設很長，若誤用它，測試會等 60 秒
        JevClient client = client(Duration.ofMillis(300), Duration.ofSeconds(60));
        jev.blockRequests();

        long start = System.nanoTime();
        assertFailure(() -> client.call(Map.of("model", "m")), JevFailureType.TIMEOUT);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(jev.awaitRequests(1, 5_000)).isTrue();
        assertThat(jev.requestCount()).isEqualTo(1);
        assertThat(elapsed).isLessThan(LOOSE_UPPER_BOUND);
    }

    /** 同一個客戶端先後用兩種逾時呼叫都正常（各自的連線逾時設定互不影響）。 */
    @Test
    void sameClient_worksWithBothTimeouts() {
        JevClient client = client(Duration.ofSeconds(10), Duration.ofSeconds(5));

        byte[] fromAsk = client.call(Map.of("model", "m"), Duration.ofSeconds(5));
        byte[] fromB = client.call(Map.of("model", "m"));
        byte[] fromAskAgain = client.call(Map.of("model", "m"), Duration.ofSeconds(5));

        assertThat(new String(fromAsk, StandardCharsets.UTF_8)).contains("answers");
        assertThat(new String(fromB, StandardCharsets.UTF_8)).contains("answers");
        assertThat(new String(fromAskAgain, StandardCharsets.UTF_8)).contains("answers");
        assertThat(jev.requestCount()).isEqualTo(3);
    }

    @Test
    void explicitTimeout_keepsBearerKeyAndJsonHeaders() {
        client(Duration.ofSeconds(10), Duration.ofSeconds(5)).call(Map.of("model", "jev-latest"), Duration.ofSeconds(5));

        FakeJevServer.Received request = jev.requests().get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.authorization()).isEqualTo("Bearer " + FAKE_KEY);
        assertThat(request.contentType()).startsWith("application/json");
        assertThat(request.body()).contains("\"model\":\"jev-latest\"");
    }

    @Test
    void explicitTimeout_non2xxIsUpstreamError_andRedirectIsNotFollowed() {
        JevClient client = client(Duration.ofSeconds(10), Duration.ofSeconds(5));

        jev.respond(500, "RAW-UPSTREAM-BODY");
        assertFailure(() -> client.call(Map.of(), Duration.ofSeconds(5)), JevFailureType.UPSTREAM_ERROR);

        jev.respond(200, "{}");
        jev.redirectRequests();
        assertFailure(() -> client.call(Map.of(), Duration.ofSeconds(5)), JevFailureType.UPSTREAM_ERROR);
        assertThat(jev.redirectTargetCount()).isZero();
    }

    @Test
    void explicitTimeout_connectionRefusedIsCallError() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = socket.getLocalPort();
        }
        JevClient client = new JevClient(new JevProperties(FAKE_KEY, "http://127.0.0.1:" + closedPort + "/v1/systemone",
                Duration.ofSeconds(10), Duration.ofSeconds(5), 0.7, null), new ObjectMapper());

        assertFailure(() -> client.call(Map.of(), Duration.ofSeconds(5)), JevFailureType.CALL_ERROR);
    }

    @Test
    void nonPositiveOrMissingTimeout_isCallError_andSendsNothing() {
        JevClient client = client(Duration.ofSeconds(10), Duration.ofSeconds(5));

        assertFailure(() -> client.call(Map.of(), Duration.ZERO), JevFailureType.CALL_ERROR);
        assertFailure(() -> client.call(Map.of(), Duration.ofMillis(-1)), JevFailureType.CALL_ERROR);
        assertFailure(() -> client.call(Map.of(), null), JevFailureType.CALL_ERROR);
        assertThat(jev.requestCount()).isZero();
    }

    @Test
    void failureMessages_neverContainKeyOrResponseBody() {
        jev.respond(500, "RAW-UPSTREAM-BODY");

        assertThatThrownBy(() -> client(Duration.ofSeconds(10), Duration.ofSeconds(5))
                .call(Map.of(), Duration.ofSeconds(5)))
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(FAKE_KEY, "RAW-UPSTREAM-BODY"));
    }
}
