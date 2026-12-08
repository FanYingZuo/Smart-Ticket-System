package com.smartticket.aiassist.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.security.TestTokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 金鑰為空時，呼叫模型才失敗並走既有錯誤處理（architecture.md 5.1）。模型是回 401 的本機假伺服器。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "OPENAI_API_KEY=")
class MissingOpenAiKeyApiTest {

    private static final List<String> AUTHORIZATIONS = new CopyOnWriteArrayList<>();
    private static final String MODEL_URL = startModel();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
    }

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void triageAndChatReturn503() throws Exception {
        String service = TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("SERVICE"))).build());

        assertUnavailable(post("/internal/triage", service, "{\"title\":\"t\"}"));
        assertUnavailable(post("/api/assistant/chat", TestTokens.valid(), "{\"message\":\"把 #1 轉給網路組\"}"));

        assertThat(AUTHORIZATIONS).containsExactly("Bearer not-configured", "Bearer not-configured");
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("AI_UNAVAILABLE");
    }

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + token)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String startModel() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                AUTHORIZATIONS.add(exchange.getRequestHeaders().getFirst("Authorization"));
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
            });
            server.start();
            return "http://127.0.0.1:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
