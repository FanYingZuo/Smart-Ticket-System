package com.smartticket.ticket.jev;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.messaging.PoisonMessageException;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 消費「Jev 判斷結果」的 log（architecture.md 4.2、5.2）：每一行都帶訊息 header 的 request id，
 * 且不含工單的 title、description 或訊息原文。以實際的 logback-spring.xml 寫入的一般層檔案驗證。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JevResultLogTest {

    private static final String EVENT_ID = "0b0c7a3e-1111-4222-8333-444455556666";

    @Autowired
    private JevResultHandler handler;

    @Autowired
    private TicketRepository ticketRepository;

    @Test
    void processingLogs_carryHeaderRequestId_andNoTicketContent() throws IOException {
        String unique = UUID.randomUUID().toString().substring(0, 8);
        String title = "JEV-LOG-TITLE-" + unique;
        String description = "JEV-LOG-DESCRIPTION-" + unique;
        Long id = ticket(title, description);
        String written = "jev-written-" + unique;
        String outOfRange = "jev-range-" + unique;
        String missing = "jev-missing-" + unique;
        String poison = "jev-poison-" + unique;

        handler.handle(result(id, "3.50"), written);
        handler.handle(result(id, "9.99"), outOfRange);
        handler.handle(result(999_999_999L, "3.00"), missing);
        // 毒訊息夾帶工單內容時也不寫進 log
        assertThatThrownBy(() -> handler.handle(("{\"title\":\"" + title + "\",\"description\":\""
                + description + "\"}").getBytes(StandardCharsets.UTF_8), poison))
                .isInstanceOf(PoisonMessageException.class);

        List<String> lines = Files.readAllLines(generalLogFile(), StandardCharsets.UTF_8);
        assertThat(linesWith(lines, written)).singleElement().asString()
                .contains(" INFO ", "已寫入 Jev 判斷結果", "ticketId=" + id, "eventId=" + EVENT_ID);
        assertThat(linesWith(lines, outOfRange)).hasSize(2)
                .anySatisfy(line -> assertThat(line).contains(" WARN ", "difficultyScore"))
                .anySatisfy(line -> assertThat(line).contains(" INFO ", "已寫入 Jev 判斷結果"));
        assertThat(linesWith(lines, missing)).singleElement().asString()
                .contains(" WARN ", "找不到工單", "ticketId=999999999");
        assertThat(linesWith(lines, poison)).singleElement().asString().contains(" WARN ", "不重試");
        assertThat(lines).noneMatch(line -> line.contains(title) || line.contains(description));
    }

    private Long ticket(String title, String description) {
        Ticket ticket = new Ticket();
        ticket.setTitle(title);
        ticket.setDescription(description);
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(TicketStatus.OPEN);
        return ticketRepository.save(ticket).getId();
    }

    private static byte[] result(long ticketId, String difficultyScore) {
        return ("{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":" + ticketId + ",\"needsEscalation\":true,"
                + "\"securityIncident\":false,\"difficultyScore\":" + difficultyScore
                + ",\"urgencyScore\":2,\"impactScore\":null}").getBytes(StandardCharsets.UTF_8);
    }

    /** log 格式在層級後面印出 [request id]（config/application.yml 的 logging.pattern.level）。 */
    private static List<String> linesWith(List<String> lines, String requestId) {
        return lines.stream().filter(line -> line.contains("[" + requestId + "]")).toList();
    }

    /** Spring Boot 在同一個 JVM 不一定重新初始化 Logback，log 檔路徑由使用中的 appender 取得（同 LogFileTest）。 */
    @SuppressWarnings("unchecked")
    private static Path generalLogFile() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        RollingFileAppender<ILoggingEvent> appender = (RollingFileAppender<ILoggingEvent>)
                context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("GENERAL_FILE");
        return Path.of(appender.getFile());
    }
}
