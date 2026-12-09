package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import com.smartticket.aiassist.security.TestTokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Jev 降級事件實際寫入重要層的檔案（architecture.md 4.2、5.2）：以實際的 logback-spring.xml，
 * WARN 加重要標記的紀錄同時出現在 general.log 與 important.log，內容只有工單 id、事件 id、題目與失敗類型。
 * 紀錄與呼叫在同一個執行緒同步寫入，不需要等待。金鑰覆寫為空字串，因此不會呼叫 Jev。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "ai.jev.api-key="
})
class JevDegradationLogFileTest {

    private static final String SECRET_TITLE = "SECRET-TITLE-5501";
    private static final String SECRET_DESCRIPTION = "SECRET-DESCRIPTION-5502";

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Autowired
    private JevAssessmentService assessmentService;

    @Test
    void degradationEvents_areWrittenToImportantAndGeneralFiles_withoutTicketContent() {
        String eventId = UUID.randomUUID().toString();

        assessmentService.assess(new TicketCreatedMessage(
                eventId, 987654L, SECRET_TITLE, SECRET_DESCRIPTION, "P2", "NETWORK", null));

        for (String appenderName : new String[] {"IMPORTANT_FILE", "GENERAL_FILE"}) {
            List<String> lines = read(appenderName).lines().filter(line -> line.contains(eventId)).toList();
            assertThat(lines).as(appenderName).hasSize(5);
            assertThat(String.join("\n", lines)).as(appenderName)
                    .contains(" WARN ", "ticketId=987654", "失敗類型=NOT_CONFIGURED", "題目=needs_escalation",
                            "題目=security_incident", "題目=difficulty", "題目=urgency", "題目=impact")
                    .doesNotContain(SECRET_TITLE, SECRET_DESCRIPTION);
        }
        assertThat(read("IMPORTANT_FILE")).doesNotContain(SECRET_TITLE, SECRET_DESCRIPTION);
    }

    @SuppressWarnings("unchecked")
    private static String read(String appenderName) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        RollingFileAppender<ILoggingEvent> appender = (RollingFileAppender<ILoggingEvent>) context
                .getLogger(Logger.ROOT_LOGGER_NAME).getAppender(appenderName);
        try {
            return Files.readString(Path.of(appender.getFile()));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
