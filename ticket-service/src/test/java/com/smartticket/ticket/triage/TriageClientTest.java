package com.smartticket.ticket.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Client Credentials 與分類呼叫（architecture.md 4.1、5.1），以本機假伺服器驗證。 */
class TriageClientTest {

    private static final String SECRET = "fake-client-secret";
    private static final Duration TIMEOUT = Duration.ofMillis(800);

    private final FakeServices fake = new FakeServices();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        fake.close();
    }

    private TriageClient client() {
        return client(fake.url(), fake.tokenUri());
    }

    private TriageClient client(String url, String tokenUri) {
        return new TriageClient(
                new TriageProperties(true, url, TIMEOUT, TIMEOUT, tokenUri, SECRET), objectMapper);
    }

    private static TriageFailure failureOf(TriageClient client) {
        TriageCallException e = catchThrowableOfType(
                () -> client.classify("t", "d", "req-1"), TriageCallException.class);
        assertThat(e).isNotNull();
        assertThat(e.getCause()).isNull();
        return e.failure();
    }

    @Test
    void sendsClientCredentialsThenBearerTokenRequestIdAndBody() throws Exception {
        TriageResponse response = client().classify("無法連網", "整層樓", "req-triage-1");

        assertThat(response).isEqualTo(new TriageResponse("NETWORK", "P1", "network"));
        assertThat(fake.tokenCalls).singleElement().satisfies(call -> {
            assertThat(URLDecoder.decode(call.body(), StandardCharsets.UTF_8))
                    .contains("grant_type=client_credentials");
            assertThat(call.authorization()).isEqualTo("Basic " + Base64.getEncoder()
                    .encodeToString(("ticket-service:" + SECRET).getBytes(StandardCharsets.UTF_8)));
        });
        assertThat(fake.triageCalls).hasSize(1);
        FakeServices.Call call = fake.triageCalls.get(0);
        assertThat(call.authorization()).isEqualTo("Bearer fake-token-1");
        assertThat(call.requestId()).isEqualTo("req-triage-1");
        JsonNode body = objectMapper.readTree(call.body());
        assertThat(body.size()).isEqualTo(2);
        assertThat(body.get("title").asText()).isEqualTo("無法連網");
        assertThat(body.get("description").asText()).isEqualTo("整層樓");
    }

    @Test
    void tokenIsCachedAcrossCalls() {
        TriageClient client = client();

        client.classify("a", null, null);
        client.classify("b", null, null);

        assertThat(fake.tokenCalls).hasSize(1);
        assertThat(fake.triageCalls).extracting(FakeServices.Call::authorization)
                .containsExactly("Bearer fake-token-1", "Bearer fake-token-1");
        assertThat(fake.triageCalls).extracting(FakeServices.Call::requestId).containsOnlyNulls();
    }

    /** 剩餘效期不到 60 秒的 Token 在過期前就重新取得。 */
    @Test
    void tokenAboutToExpireIsRenewed() {
        fake.tokenExpiresIn = 30;
        TriageClient client = client();

        client.classify("a", null, null);
        client.classify("b", null, null);

        assertThat(fake.triageCalls).extracting(FakeServices.Call::authorization)
                .containsExactly("Bearer fake-token-1", "Bearer fake-token-2");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 500})
    void tokenEndpointErrorMeansTokenUnavailable(int status) {
        fake.tokenStatus = status;

        assertThat(failureOf(client())).isEqualTo(TriageFailure.TOKEN_UNAVAILABLE);
        assertThat(fake.triageCalls).isEmpty();
    }

    @Test
    void slowTokenEndpointTimesOut() {
        fake.tokenDelayMillis = 5000;
        long start = System.nanoTime();

        assertThat(failureOf(client())).isEqualTo(TriageFailure.TOKEN_UNAVAILABLE);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
        assertThat(fake.triageCalls).isEmpty();
    }

    @Test
    void unreachableTokenEndpointMeansTokenUnavailable() {
        TriageClient client = client(fake.url(), FakeServices.unreachableUrl() + "/token");

        assertThat(failureOf(client)).isEqualTo(TriageFailure.TOKEN_UNAVAILABLE);
    }

    @ParameterizedTest
    @CsvSource({"401,AUTH_REJECTED", "403,AUTH_REJECTED", "503,HTTP_ERROR", "500,HTTP_ERROR", "404,HTTP_ERROR",
            "201,HTTP_ERROR", "302,HTTP_ERROR"})
    void nonOkStatus(int status, TriageFailure expected) {
        fake.triageStatus = status;

        assertThat(failureOf(client())).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[1]", "\"text\"", "null"})
    void unparsableBody(String body) {
        fake.triageBody = body;

        assertThat(failureOf(client())).isEqualTo(TriageFailure.INVALID_RESPONSE);
    }

    @Test
    void missingOrNonTextFieldsBecomeNull() {
        fake.triageBody = "{\"category\":5,\"priority\":\"P2\"}";

        assertThat(client().classify("t", null, null)).isEqualTo(new TriageResponse(null, "P2", null));
    }

    @Test
    void slowResponseTimesOut() {
        fake.triageDelayMillis = 5000;

        assertThat(failureOf(client())).isEqualTo(TriageFailure.TIMEOUT);
    }

    /** 逾時須涵蓋回應內容，不只是回應 header。 */
    @Test
    void stalledResponseBodyTimesOut() {
        fake.triageBodyDelayMillis = 5000;
        long start = System.nanoTime();

        assertThat(failureOf(client())).isEqualTo(TriageFailure.TIMEOUT);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
    }

    @Test
    void unreachableService() {
        TriageClient client = client(FakeServices.unreachableUrl(), fake.tokenUri());

        assertThat(failureOf(client)).isIn(TriageFailure.CONNECTION_ERROR, TriageFailure.TIMEOUT);
    }

    @Test
    void propertiesToStringDoesNotExposeSecret() {
        assertThat(new TriageProperties(true, "u", TIMEOUT, TIMEOUT, "t", SECRET).toString())
                .doesNotContain(SECRET);
    }
}
