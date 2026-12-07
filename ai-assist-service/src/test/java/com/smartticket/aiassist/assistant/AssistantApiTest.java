package com.smartticket.aiassist.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.security.TestTokens;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 以本機假的 OpenAI 與 ticket-service 走完整條路徑，使用真正的 Spring AI function calling 流程；
 * 不連外、不需要金鑰。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "spring.ai.retry.max-attempts=1",
        "ai.assistant.timeout=3s",
        "ai.assistant.ticket-service-timeout=1s"
})
class AssistantApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NETWORK_ARGS = "{\"ticketId\":1234,\"team\":\"network\"}";
    private static final String COMMAND = "把 #1234 轉給網路組";

    private static final List<String> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<TicketCall> TICKET_CALLS = new CopyOnWriteArrayList<>();

    private static volatile String modelReply;
    private static volatile int modelStatus;
    private static volatile int ticketStatus;
    private static volatile String ticketBody;
    private static volatile long modelDelayMillis;
    private static volatile long ticketDelayMillis;

    private static final String MODEL_URL = start(exchange -> {
        MODEL_REQUESTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        sleep(modelDelayMillis);
        respond(exchange, modelStatus, modelReply);
    });
    private static final String TICKET_URL = start(exchange -> {
        TICKET_CALLS.add(new TicketCall(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("X-Request-Id"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        sleep(ticketDelayMillis);
        respond(exchange, ticketStatus, ticketBody);
    });

    record TicketCall(String method, String path, String authorization, String requestId, String body) {
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
        registry.add("ai.assistant.ticket-service-url", () -> TICKET_URL);
    }

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        MODEL_REQUESTS.clear();
        TICKET_CALLS.clear();
        modelStatus = 200;
        modelReply = "{}";
        ticketStatus = 200;
        ticketBody = "{}";
        modelDelayMillis = 0;
        ticketDelayMillis = 0;
    }

    @Test
    void assignTicketIsCalledWithCallersTokenAndRequestId() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", "{\"ticketId\":1234,\"team\":\"Network\"}"));
        String token = TestTokens.bearer();

        HttpResponse<String> response = chat(COMMAND, token);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.at("/action/success").asBoolean()).isTrue();
        assertThat(body.get("reply").asText()).isEqualTo("工單 1234 已轉派給 network");
        assertThat(TICKET_CALLS).singleElement().satisfies(call -> {
            assertThat(call.method()).isEqualTo("PUT");
            assertThat(call.path()).isEqualTo("/api/tickets/1234/assign");
            assertThat(call.authorization()).isEqualTo(token);
            assertThat(call.requestId()).isEqualTo("req-assistant-1");
            assertThat(call.body()).contains("\"team\":\"network\"");
        });
        // returnDirect：函式結果不再送回模型
        assertThat(MODEL_REQUESTS).hasSize(1);
        // 白名單只有一個函式，且 Token 不送給模型
        JsonNode sent = JSON.readTree(MODEL_REQUESTS.get(0));
        assertThat(sent.get("tools")).hasSize(1);
        assertThat(sent.at("/tools/0/function/name").asText()).isEqualTo("assignTicket");
        assertThat(MODEL_REQUESTS.get(0)).doesNotContain(token.substring("Bearer ".length()));
    }

    @Test
    void invalidArgumentsNeverReachTicketService() throws Exception {
        for (String arguments : List.of(
                "{\"ticketId\":1234,\"team\":\"finance\"}",
                "{\"ticketId\":9999,\"team\":\"network\"}",
                "{\"ticketId\":123,\"team\":\"network\"}",
                "{\"ticketId\":-1,\"team\":\"network\"}",
                "{\"team\":\"network\"}")) {
            modelReply = toolCalls(call("1", "assignTicket", arguments));

            JsonNode body = JSON.readTree(chat(COMMAND, TestTokens.bearer()).body());

            assertThat(body.at("/action/code").asText()).as(arguments).isEqualTo("INVALID_ARGUMENT");
        }
        assertThat(TICKET_CALLS).isEmpty();
    }

    @Test
    void onlyOneAssignmentPerRequest() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", NETWORK_ARGS),
                call("2", "assignTicket", "{\"ticketId\":1234,\"team\":\"software\"}"));

        JsonNode body = JSON.readTree(chat(COMMAND, TestTokens.bearer()).body());

        assertThat(TICKET_CALLS).hasSize(1);
        assertThat(body.at("/action/team").asText()).isEqualTo("network");
    }

    @Test
    void functionOutsideWhitelistIsNotExecuted() throws Exception {
        modelReply = toolCalls(call("1", "deleteTicket", "{\"ticketId\":1234}"));

        assertError(chat("刪掉 #1234", TestTokens.bearer()), 503, "AI_UNAVAILABLE");
        assertThat(TICKET_CALLS).isEmpty();
    }

    @Test
    void ticketServiceRejectionIsRelayed() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", NETWORK_ARGS));
        ticketStatus = 403;
        ticketBody = "{\"code\":\"FORBIDDEN\",\"message\":\"沒有權限轉派此工單\"}";

        JsonNode body = JSON.readTree(chat(COMMAND, TestTokens.bearer()).body());

        assertThat(body.at("/action/success").asBoolean()).isFalse();
        assertThat(body.at("/action/code").asText()).isEqualTo("FORBIDDEN");
        assertThat(body.get("reply").asText()).isEqualTo("沒有權限轉派此工單");
    }

    @Test
    void ticketServiceFailureIsReportedAsUnknownOutcome() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", NETWORK_ARGS));
        ticketStatus = 500;

        JsonNode body = JSON.readTree(chat(COMMAND, TestTokens.bearer()).body());

        assertThat(body.at("/action/code").asText()).isEqualTo("TICKET_SERVICE_UNAVAILABLE");
        assertThat(TICKET_CALLS).hasSize(1);
    }

    @Test
    void plainAnswerHasNoAction() throws Exception {
        modelReply = completion(Map.of("role", "assistant", "content", "請提供工單編號"), "stop");

        JsonNode body = JSON.readTree(chat("幫我轉單", TestTokens.bearer()).body());

        assertThat(body.get("reply").asText()).isEqualTo("（本次未執行任何操作）請提供工單編號");
        assertThat(body.get("action").isNull()).isTrue();
        assertThat(TICKET_CALLS).isEmpty();
    }

    @Test
    void numberNotWrittenAsTicketIdIsRejected() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", "{\"ticketId\":3,\"team\":\"network\"}"));

        JsonNode body = JSON.readTree(chat("把 #5 轉給網路組，已經等 3 天", TestTokens.bearer()).body());

        assertThat(body.at("/action/code").asText()).isEqualTo("INVALID_ARGUMENT");
        assertThat(TICKET_CALLS).isEmpty();
    }

    @Test
    void modelTimeoutReturns503WithoutAssigning() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", NETWORK_ARGS));
        modelDelayMillis = 5000;

        assertError(chat(COMMAND, TestTokens.bearer()), 503, "AI_UNAVAILABLE");
        // 逾時後模型的回覆才到，也不得再執行
        sleep(3000);
        assertThat(TICKET_CALLS).isEmpty();
    }

    @Test
    void ticketServiceTimeoutIsReportedAsUnknownOutcome() throws Exception {
        modelReply = toolCalls(call("1", "assignTicket", NETWORK_ARGS));
        ticketDelayMillis = 2000;

        JsonNode body = JSON.readTree(chat(COMMAND, TestTokens.bearer()).body());

        assertThat(body.at("/action/code").asText()).isEqualTo("TICKET_SERVICE_UNAVAILABLE");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void modelErrorReturns503() throws Exception {
        modelStatus = 500;

        assertError(chat(COMMAND, TestTokens.bearer()), 503, "AI_UNAVAILABLE");
        assertThat(TICKET_CALLS).isEmpty();
    }

    @Test
    void authenticationRoleAndBodyChecksHappenBeforeCallingModel() throws Exception {
        String twoRoles = "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("ADMIN", "ENGINEER")))
                .build());

        assertError(chat(COMMAND, null), 401, "UNAUTHORIZED");
        assertError(chat(COMMAND, twoRoles), 403, "FORBIDDEN");
        assertError(chat(" ", TestTokens.bearer()), 400, "VALIDATION_FAILED");
        assertError(chat("a".repeat(2001), TestTokens.bearer()), 400, "VALIDATION_FAILED");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    /** 沒有業務角色（含服務帳號的 SERVICE）一律 403（architecture.md 4.1）。 */
    @Test
    void tokenWithoutBusinessRoleIsForbidden() throws Exception {
        for (List<String> roles : List.of(List.<String>of(), List.of("SERVICE"), List.of("offline_access"))) {
            String token = "Bearer " + TestTokens.sign(TestTokens.claims()
                    .claim("realm_access", Map.of("roles", roles))
                    .build());
            assertError(chat(COMMAND, token), 403, "FORBIDDEN");
        }
        String noRealmAccess = "Bearer " + TestTokens.sign(TestTokens.claims().claim("realm_access", null).build());
        assertError(chat(COMMAND, noRealmAccess), 403, "FORBIDDEN");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    private HttpResponse<String> chat(String message, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/assistant/chat"))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", "req-assistant-1")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("message", message))));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) throws IOException {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("X-Request-Id")).contains("req-assistant-1");
        assertThat(JSON.readTree(response.body()).get("code").asText()).isEqualTo(code);
    }

    private static Map<String, Object> call(String id, String name, String arguments) {
        return Map.of("id", "call_" + id, "type", "function",
                "function", Map.of("name", name, "arguments", arguments));
    }

    @SafeVarargs
    private static String toolCalls(Map<String, Object>... calls) {
        return completion(Map.of("role", "assistant", "tool_calls", List.of(calls)), "tool_calls");
    }

    private static String completion(Map<String, Object> message, String finishReason) {
        try {
            return JSON.writeValueAsString(Map.of(
                    "id", "chatcmpl-test", "object", "chat.completion", "created", 0, "model", "test",
                    "choices", List.of(Map.of("index", 0, "message", message, "finish_reason", finishReason))));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String start(HttpHandler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", handler);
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

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
