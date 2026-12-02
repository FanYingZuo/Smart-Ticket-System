package com.smartticket.aiassist.triage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/** 全部 mock ChatModel，不呼叫真實 OpenAI、不需 API Key。 */
class TicketTriageServiceTest {

    private static final String SECRET_TITLE = "VPN-SECRET-TITLE";
    private static final String SECRET_DESC = "desc-with-password-hunter2";

    private ChatModel chatModel;
    private TicketTriageService service;
    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void setUp() {
        chatModel = mock(ChatModel.class);
        service = newService(Duration.ofSeconds(2));
        logger = (Logger) LoggerFactory.getLogger(TicketTriageService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        service.shutdown();
    }

    private TicketTriageService newService(Duration timeout) {
        return new TicketTriageService(chatModel, new TriageProperties(
                timeout, 200.0, List.of("NETWORK", "SOFTWARE"), List.of("general", "network", "software")));
    }

    private static ChatResponse reply(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static String json(String category, String priority, String team, String hours) {
        return "{\"category\":" + category + ",\"priority\":" + priority
                + ",\"suggestedTeam\":" + team + ",\"estimatedHours\":" + hours + "}";
    }

    private TriageResult run(String modelText) {
        when(chatModel.call(any(Prompt.class))).thenReturn(reply(modelText));
        return service.triage(SECRET_TITLE, SECRET_DESC);
    }

    @Test
    void validResponseReturnsStructuredObject() {
        TriageResult r = run(json("\"NETWORK\"", "\"P2\"", "\"network\"", "4.5"));
        assertThat(r.isSuccess()).isTrue();
        assertThat(r.triage()).isEqualTo(new TicketTriage("NETWORK", "P2", "network", 4.5));
    }

    @Test
    void markdownFencedJsonIsAccepted() {
        TriageResult r = run("```json\n" + json("\"software\"", "\"p1\"", "\"Software\"", "2") + "\n```");
        assertThat(r.isSuccess()).isTrue();
        assertThat(r.triage()).isEqualTo(new TicketTriage("SOFTWARE", "P1", "software", 2.0));
    }

    @Test
    void invalidPriorityFails() {
        assertThat(run(json("\"NETWORK\"", "\"P9\"", "\"network\"", "4")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
    }

    @Test
    void categoryNotInWhitelistFails() {
        assertThat(run(json("\"HARDWARE\"", "\"P2\"", "\"network\"", "4")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
    }

    @Test
    void teamNotInWhitelistFails() {
        assertThat(run(json("\"NETWORK\"", "\"P2\"", "\"unknown\"", "4")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
    }

    @Test
    void nonPositiveHoursFail() {
        assertThat(run(json("\"NETWORK\"", "\"P2\"", "\"network\"", "0")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
        assertThat(run(json("\"NETWORK\"", "\"P2\"", "\"network\"", "-3")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
        assertThat(run(json("\"NETWORK\"", "\"P2\"", "\"network\"", "null")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
        assertThat(run(json("\"NETWORK\"", "\"P2\"", "\"network\"", "100000")).failure())
                .isEqualTo(TriageFailure.INVALID_RESPONSE);
    }

    @Test
    void unparsableJsonFails() {
        assertThat(run("this is not json").failure()).isEqualTo(TriageFailure.PARSE_ERROR);
    }

    @Test
    void emptyResponseFails() {
        assertThat(run("").failure()).isEqualTo(TriageFailure.PARSE_ERROR);
    }

    @Test
    void modelExceptionDoesNotPropagate() {
        when(chatModel.call(any(Prompt.class)))
                .thenThrow(new RuntimeException("401 Bearer sk-FAKE-KEY " + SECRET_DESC));
        TriageResult r = service.triage(SECRET_TITLE, SECRET_DESC);
        assertThat(r.failure()).isEqualTo(TriageFailure.CALL_ERROR);
    }

    @Test
    void slowModelTimesOut() {
        TicketTriageService fast = newService(Duration.ofMillis(100));
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            Thread.sleep(3000);
            return reply(json("\"NETWORK\"", "\"P2\"", "\"network\"", "4"));
        });
        long start = System.nanoTime();
        TriageResult r = fast.triage(SECRET_TITLE, SECRET_DESC);
        fast.shutdown();
        assertThat(r.failure()).isEqualTo(TriageFailure.TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void warnLogContainsNeitherTicketContentNorSecrets() {
        when(chatModel.call(any(Prompt.class)))
                .thenThrow(new RuntimeException("401 Bearer sk-FAKE-KEY " + SECRET_DESC + SECRET_TITLE));
        service.triage(SECRET_TITLE, SECRET_DESC);
        run("not json");
        run(json("\"NETWORK\"", "\"P9\"", "\"network\"", "4"));

        assertThat(appender.list).hasSize(3);
        for (ILoggingEvent e : appender.list) {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            String all = e.getFormattedMessage() + e.getThrowableProxy();
            assertThat(all).doesNotContain(SECRET_TITLE, SECRET_DESC, "sk-FAKE-KEY", "Bearer");
        }
    }

    @Test
    void promptContainsTicketContentAndAllowedValues() {
        Prompt prompt = service.buildPrompt(SECRET_TITLE, SECRET_DESC);
        String text = prompt.getContents();
        assertThat(text).contains(SECRET_TITLE, SECRET_DESC, "NETWORK", "SOFTWARE",
                "general", "network", "software", "P1", "P2", "P3", "estimatedHours");
    }
}
