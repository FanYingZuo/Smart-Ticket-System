package com.smartticket.ticket.controller;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.JWTClaimsSet;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketCreatedEvent;
import com.smartticket.ticket.event.TicketEventPublisher;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.security.TestTokens;
import com.smartticket.ticket.service.SlaCalculatorProvider;
import com.smartticket.ticket.sla.SlaDueTimes;
import com.smartticket.ticket.triage.FakeServices;
import com.smartticket.ticket.triage.TriageClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * AI 分類接入建單的完整路徑（architecture.md 5.1、8.1）：建單 API → Client Credentials → 分類 → 存單與分派。
 * token 與分類端點都是本機假伺服器。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ticket.triage.enabled=true",
        "ticket.triage.client-secret=fake-client-secret",
        "ticket.triage.timeout=1s",
        "ticket.triage.token-timeout=1s"
})
class TicketCreateTriageTest {

    private static final FakeServices FAKE = new FakeServices();
    private static final String TITLE = "title-must-not-be-logged";
    private static final String DESCRIPTION = "description-must-not-be-logged";
    private static final String BODY = "{\"title\":\"" + TITLE + "\",\"description\":\"" + DESCRIPTION
            + "\",\"priority\":\"P3\",\"category\":\"SOFTWARE\"}";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("ticket.triage.url", FAKE::url);
        registry.add("ticket.triage.token-uri", FAKE::tokenUri);
    }

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private SlaCalculatorProvider slaCalculatorProvider;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @SpyBean
    private TriageClient triageClient;

    @MockBean
    private TicketEventPublisher eventPublisher;

    private Logger rootLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        FAKE.reset();
        removeCachedToken();
        rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        appender = new ListAppender<>();
        appender.list = new CopyOnWriteArrayList<>();
        appender.start();
        rootLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(appender);
    }

    @Test
    void successUsesAiResultForTicketSlaAssignmentAndEvent() throws Exception {
        FAKE.triageBody = FakeServices.result("NETWORK", "P1", "software");

        Ticket saved = create(BODY);

        assertThat(saved.getCategory()).isEqualTo("NETWORK");
        assertThat(saved.getPriority()).isEqualTo(Priority.P1);
        // suggestedTeam 只供顯示，實際組別由 category 決定
        assertThat(saved.getSuggestedTeam()).isEqualTo("software");
        assertThat(saved.getAssignedTeam()).isEqualTo("network");
        SlaDueTimes expected = slaCalculatorProvider.current().dueTimes(Priority.P1, saved.getCreatedAt());
        assertThat(saved.getResponseDueAt()).isEqualTo(expected.responseDueAt());
        assertThat(saved.getResolutionDueAt()).isEqualTo(expected.resolutionDueAt());

        ArgumentCaptor<TicketCreatedEvent> event = ArgumentCaptor.forClass(TicketCreatedEvent.class);
        verify(eventPublisher).publish(event.capture());
        assertThat(event.getValue().priority()).isEqualTo(Priority.P1);
        assertThat(event.getValue().category()).isEqualTo("NETWORK");

        assertThat(FAKE.triageCalls).singleElement().satisfies(call -> {
            assertThat(call.authorization()).isEqualTo("Bearer fake-token-1");
            assertThat(call.requestId()).isEqualTo("req-create-triage");
        });
        assertNoSensitiveLog();
    }

    @Test
    void otherCategoryGoesToDefaultTeam() throws Exception {
        FAKE.triageBody = FakeServices.result("OTHER", "P2", "general");

        Ticket saved = create("{\"title\":\"t\",\"priority\":\"P2\",\"category\":\"NETWORK\"}");

        assertThat(saved.getCategory()).isEqualTo("OTHER");
        assertThat(saved.getSuggestedTeam()).isEqualTo("general");
        assertThat(saved.getAssignedTeam()).isEqualTo("general");
        assertThat(saved.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(jdbcTemplate.queryForList(
                "SELECT reason FROM status_transitions WHERE ticket_id = ?", String.class, saved.getId()))
                .singleElement().asString().contains("使用預設組別 general");
    }

    @Test
    void aiCallHappensOutsideTransaction() throws Exception {
        List<Boolean> transactionActive = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            return invocation.callRealMethod();
        }).when(triageClient).classify(any(), any(), any());

        create(BODY);

        assertThat(transactionActive).containsExactly(false);
    }

    @ParameterizedTest(name = "token={0} triage={1} -> {2} {3}")
    @CsvSource({
            "200,503,WARN,HTTP_ERROR",
            "200,401,ERROR,AUTH_REJECTED",
            "200,403,ERROR,AUTH_REJECTED",
            "401,200,ERROR,TOKEN_UNAVAILABLE"
    })
    void failureFallsBackToRequestValues(int tokenStatus, int triageStatus, String level, String type)
            throws Exception {
        FAKE.tokenStatus = tokenStatus;
        FAKE.triageStatus = triageStatus;

        assertFallback(level, type);
    }

    @Test
    void timeoutFallsBackToRequestValues() throws Exception {
        FAKE.triageDelayMillis = 4000;

        assertFallback("WARN", "TIMEOUT");
    }

    @Test
    void invalidResultFallsBackToRequestValues() throws Exception {
        FAKE.triageBody = FakeServices.result("NETWORK", "P9", "network");

        assertFallback("WARN", "INVALID_RESPONSE");
    }

    @Test
    void rejectedRequestsNeverCallAi() throws Exception {
        assertThat(post("{\"title\":\"\",\"priority\":\"P2\"}", List.of("EMPLOYEE")).statusCode()).isEqualTo(400);
        assertThat(post(BODY, List.of("EMPLOYEE", "ADMIN")).statusCode()).isEqualTo(403);

        assertThat(FAKE.tokenCalls).isEmpty();
        assertThat(FAKE.triageCalls).isEmpty();
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void tokenWithoutSubjectGets403WithoutCallingAi() throws Exception {
        HttpResponse<String> response = post(BODY, TestTokens.claims()
                .subject(null)
                .claim("realm_access", Map.of("roles", List.of("EMPLOYEE")))
                .build());

        assertThat(response.statusCode()).isEqualTo(403);
        verify(triageClient, never()).classify(any(), any(), any());
        assertThat(FAKE.tokenCalls).isEmpty();
        assertThat(FAKE.triageCalls).isEmpty();
        assertThat(ticketRepository.count()).isZero();
    }

    /** 各測試共用同一個應用程式，清掉前一個測試快取的 Token。 */
    private void removeCachedToken() {
        Object manager = ReflectionTestUtils.getField(
                AopTestUtils.<TriageClient>getUltimateTargetObject(triageClient), "clientManager");
        OAuth2AuthorizedClientService authorizedClients =
                (OAuth2AuthorizedClientService) ReflectionTestUtils.getField(manager, "authorizedClientService");
        authorizedClients.removeAuthorizedClient("ticket-service", "ticket-service");
    }

    private void assertFallback(String level, String type) throws Exception {
        Ticket saved = create(BODY);

        assertThat(saved.getPriority()).isEqualTo(Priority.P3);
        assertThat(saved.getCategory()).isEqualTo("SOFTWARE");
        assertThat(saved.getSuggestedTeam()).isNull();
        assertThat(saved.getAssignedTeam()).isEqualTo("software");
        assertThat(saved.getResolutionDueAt()).isEqualTo(
                slaCalculatorProvider.current().dueTimes(Priority.P3, saved.getCreatedAt()).resolutionDueAt());
        assertThat(appender.list)
                .filteredOn(event -> event.getFormattedMessage().contains("AI 分類失敗"))
                .singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.toLevel(level));
                    assertThat(event.getFormattedMessage()).endsWith("type=" + type);
                });
        assertNoSensitiveLog();
    }

    private void assertNoSensitiveLog() {
        assertThat(appender.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                .doesNotContain(TITLE, DESCRIPTION, "fake-token", "fake-client-secret"));
    }

    private Ticket create(String body) throws Exception {
        HttpResponse<String> response = post(body, List.of("EMPLOYEE"));
        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode json = objectMapper.readTree(response.body());
        return ticketRepository.findById(json.get("id").asLong()).orElseThrow();
    }

    private HttpResponse<String> post(String body, List<String> roles) throws Exception {
        return post(body, TestTokens.claims().claim("realm_access", Map.of("roles", roles)).build());
    }

    private HttpResponse<String> post(String body, JWTClaimsSet claims) throws Exception {
        String token = TestTokens.sign(claims);
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/tickets"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("X-Request-Id", "req-create-triage")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
