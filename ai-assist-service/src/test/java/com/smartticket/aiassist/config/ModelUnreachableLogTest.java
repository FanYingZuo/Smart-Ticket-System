package com.smartticket.aiassist.config;

import com.smartticket.aiassist.security.TestTokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 連不上模型時，紀錄看得出是連線失敗（architecture.md 4.2）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "ai.triage.timeout=15s",
        "ai.assistant.timeout=15s"
})
@ExtendWith(OutputCaptureExtension.class)
class ModelUnreachableLogTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        int closedPort = closedPort();
        registry.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + closedPort);
    }

    @LocalServerPort
    private int port;

    @Test
    void connectFailure_isLogged(CapturedOutput output) throws Exception {
        ModelFailureLogTest.assertBothPaths(port, output, "rootCause=ConnectException");
    }

    /** 取得一個沒有人監聽的 port。 */
    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
