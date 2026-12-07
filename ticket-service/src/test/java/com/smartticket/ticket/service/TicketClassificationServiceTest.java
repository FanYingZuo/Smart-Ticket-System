package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.assignment.AssignmentProperties;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.triage.TriageCallException;
import com.smartticket.ticket.triage.TriageClient;
import com.smartticket.ticket.triage.TriageFailure;
import com.smartticket.ticket.triage.TriageProperties;
import com.smartticket.ticket.triage.TriageResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 分類結果的檢查規則與失敗時的 log（architecture.md 5.1「工單分類接入建單」）。 */
class TicketClassificationServiceTest {

    private static final String TITLE = "title-must-not-be-logged";
    private static final String DESCRIPTION = "description-must-not-be-logged";

    private final TriageClient client = mock(TriageClient.class);
    private final AssignmentProperties assignment = new AssignmentProperties(
            "general", Map.of("general", List.of(1L), "network", List.of(3L)), Map.of("NETWORK", "network"));

    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        logger = (Logger) LoggerFactory.getLogger(TicketClassificationService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
    }

    private TicketClassificationService service(boolean enabled) {
        TriageProperties properties = new TriageProperties(
                enabled, "http://unused", Duration.ofSeconds(1), Duration.ofSeconds(1), "http://unused", "x");
        return new TicketClassificationService(properties, client, assignment);
    }

    private void respond(String category, String priority, String team) {
        when(client.classify(any(), any(), any())).thenReturn(new TriageResponse(category, priority, team));
    }

    @Test
    void validResultIsAdopted() {
        respond("NETWORK", "P1", "network");

        assertThat(service(true).classify(TITLE, DESCRIPTION))
                .contains(new TicketClassification(Priority.P1, "NETWORK", "network"));
        assertThat(appender.list).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "finance", "Network"})
    void unknownSuggestedTeamBecomesNull(String team) {
        respond("OTHER", "P3", team);

        assertThat(service(true).classify(TITLE, DESCRIPTION))
                .contains(new TicketClassification(Priority.P3, "OTHER", null));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "P0", "P4", "p1", " P1"})
    void invalidPriorityRejectsWholeResult(String priority) {
        respond("NETWORK", priority, "network");

        assertThat(service(true).classify(TITLE, DESCRIPTION)).isEmpty();
        assertSingleLog(Level.WARN, TriageFailure.INVALID_RESPONSE);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void missingOrBlankCategoryRejectsWholeResult(String category) {
        respond(category, "P1", "network");

        assertThat(service(true).classify(TITLE, DESCRIPTION)).isEmpty();
        assertSingleLog(Level.WARN, TriageFailure.INVALID_RESPONSE);
    }

    @Test
    void categoryLengthLimitIs255() {
        respond("c".repeat(255), "P1", "network");
        assertThat(service(true).classify(TITLE, DESCRIPTION)).isPresent();

        respond("c".repeat(256), "P1", "network");
        assertThat(service(true).classify(TITLE, DESCRIPTION)).isEmpty();
        assertSingleLog(Level.WARN, TriageFailure.INVALID_RESPONSE);
    }

    @ParameterizedTest
    @EnumSource(TriageFailure.class)
    void failureIsLoggedOnceAtTheRightLevel(TriageFailure failure) {
        when(client.classify(any(), any(), any())).thenThrow(new TriageCallException(failure));

        assertThat(service(true).classify(TITLE, DESCRIPTION)).isEmpty();

        boolean configurationError =
                failure == TriageFailure.TOKEN_UNAVAILABLE || failure == TriageFailure.AUTH_REJECTED;
        assertSingleLog(configurationError ? Level.ERROR : Level.WARN, failure);
    }

    @Test
    void unexpectedExceptionNeverPropagatesOrLeaksItsMessage() {
        when(client.classify(any(), any(), any()))
                .thenThrow(new IllegalStateException(TITLE + " Bearer secret-token"));

        assertThat(service(true).classify(TITLE, DESCRIPTION)).isEmpty();
        assertSingleLog(Level.WARN, TriageFailure.UNEXPECTED_ERROR);
    }

    @Test
    void disabledNeitherCallsNorLogs() {
        assertThat(service(false).classify(TITLE, DESCRIPTION)).isEmpty();

        verifyNoInteractions(client);
        assertThat(appender.list).isEmpty();
    }

    private void assertSingleLog(Level level, TriageFailure failure) {
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(level);
            assertThat(event.getFormattedMessage()).contains("type=" + failure.name())
                    .doesNotContain(TITLE, DESCRIPTION, "Bearer", "secret-token");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }
}
