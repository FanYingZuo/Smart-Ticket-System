package com.smartticket.notification;

import com.smartticket.notification.service.PoisonMessageException;
import com.smartticket.notification.service.TicketEventHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthAndLogTest {

    private static final Path LOG_DIR = Path.of("target", "test-logs", "notification-service");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private TicketEventHandler handler;

    @Test
    void health_isUp_withoutToken_andWithoutRabbitMq() {
        ResponseEntity<String> response = restTemplate.getForEntity("/actuator/health", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    /** 處理期間的每一行 log 都帶事件的 requestId，且寫入一般層檔案。 */
    @Test
    void processingLogs_carryRequestId_inGeneralLogFile() throws IOException {
        String requestId = "log-test-" + System.nanoTime();

        handler.handle(TestEvents.json("1b0c7a3e-1111-4222-8333-44445555" + String.format("%04d", 1), requestId),
                null);

        assertThat(Files.readAllLines(LOG_DIR.resolve("general.log")))
                .anyMatch(line -> line.contains("[" + requestId + "]") && line.contains("已寫入通知歷程"));
    }

    /** 毒訊息的 WARN 帶 header 的 requestId；內容不外洩到 log。 */
    @Test
    void poisonMessageLog_usesHeaderRequestId_andDoesNotEchoBody() throws IOException {
        String requestId = "poison-test-" + System.nanoTime();

        assertThatThrownBy(() -> handler.handle("secret-token-abc".getBytes(), requestId))
                .isInstanceOf(PoisonMessageException.class);

        assertThat(Files.readAllLines(LOG_DIR.resolve("general.log")))
                .anyMatch(line -> line.contains("[" + requestId + "]") && line.contains("訊息無法處理，不重試"))
                .noneMatch(line -> line.contains("secret-token-abc"));
    }
}
