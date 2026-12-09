package com.smartticket.aiassist.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.jev.TicketCreatedTopology;
import com.smartticket.aiassist.security.TestTokens;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * RabbitMQ 不可用時服務照常啟動、HTTP API 照常運作（architecture.md 5.2、10）：
 * 監聽容器真的啟動（auto-startup 開啟），但連線的埠沒有人在聽；健康檢查不得因 RabbitMQ 變成 DOWN。
 * 其他測試把 auto-startup 關掉，只有本測試走真實的啟動流程。測試結束即關閉 context，背景的重新連線不會干擾其他測試。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "ai.jev.api-key=",
        "spring.rabbitmq.host=127.0.0.1",
        "spring.rabbitmq.connection-timeout=1s",
        "spring.rabbitmq.listener.simple.auto-startup=true"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RabbitUnavailableTest {

    /** 一個確定沒有人在聽的本機埠：先綁定取得埠號再關閉。 */
    private static final int CLOSED_PORT = closedPort();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.rabbitmq.port", () -> CLOSED_PORT);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private RabbitListenerEndpointRegistry listenerRegistry;

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** 服務已啟動（context 載入成功），且消費「工單已建立」的容器是啟動狀態，在背景重試連線。 */
    @Test
    void serviceStartsAndListenerContainerKeepsRetryingInBackground() {
        MessageListenerContainer container = listenerRegistry.getListenerContainer(TicketCreatedTopology.LISTENER_ID);

        assertThat(container).isNotNull();
        assertThat(container.isRunning()).isTrue();
    }

    /** RabbitMQ 連不上時 /actuator/health 仍是 200 UP：rabbit 健康檢查已在主設定關閉。 */
    @Test
    void health_staysUp_whenRabbitIsUnreachable() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                        .timeout(Duration.ofSeconds(20)).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }
}
