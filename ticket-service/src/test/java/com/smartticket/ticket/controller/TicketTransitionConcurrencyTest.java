package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.service.TicketTransitionService;
import com.smartticket.ticket.service.UncheckedTransitions;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import com.smartticket.ticket.security.TestTokens;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * 同一張工單的併發轉移（architecture.md 6.2、9.3）。
 * <p>
 * 交錯方式固定，不靠時序：第一個要送出 {@code UPDATE tickets} 的交易（敗方）停在送出之前，
 * 等另一個交易（勝方）完整 commit 後才放行。此時敗方已完成所有讀取、尚未取得工單的列鎖。
 * 各等待的逾時只用來避免測試卡死，不影響判定結果。
 * <p>
 * 攔截點選在讀取之後，是因為 H2 無法模擬 MySQL InnoDB REPEATABLE READ 的一致性快照：
 * 讀取全部發生在勝方寫入之前，結果就不受隔離層級差異影響。
 * <p>
 * 這個交錯只是 H2 上的模型，不代表 MySQL 的實際呈現。推斷 InnoDB 插入子表時，外鍵檢查會對 tickets 列加 S 鎖，
 * 因此真正併發時較可能呈現為 deadlock，犧牲者也不一定是這裡的敗方。「先插入子表、再更新父表」會 deadlock
 * 僅在 MySQL 8.0 以 SQL 手動重現過；經本應用程式的實際併發行為未實測。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TicketTransitionConcurrencyTest.GateConfig.class)
class TicketTransitionConcurrencyTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final long TIMEOUT_SECONDS = 20;

    private static final String EXPECTED_MESSAGE = "工單同時被其他操作更新，本次轉移未寫入，請重新讀取工單後再試";

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TicketUpdateGate updateGate;

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        executor = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        // 斷言中途失敗時也要放行敗方，並等它結束後才清資料
        updateGate.releaseAll();
        executor.shutdown();
        assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        ticketRepository.deleteAll();
    }

    /**
     * 衝突可能在兩個位置拋出：commit 時的 flush，或 Service 方法內的查詢觸發 auto flush
     * （PENDING -> RESOLVED 重算停表前）。thrownIn 為例外堆疊中應出現的方法。
     */
    @ParameterizedTest(name = "{0}：敗方 -> {1}，勝方 -> {2}（{3}）")
    @CsvSource({
            "OPEN, ASSIGNED, ASSIGNED, doCommit",
            "ASSIGNED, PENDING, RESOLVED, doCommit",
            "ASSIGNED, RESOLVED, PENDING, doCommit",
            "ASSIGNED, RESOLVED, RESOLVED, doCommit",
            "PENDING, ASSIGNED, RESOLVED, doCommit",
            "PENDING, RESOLVED, ASSIGNED, applySla",
            "PENDING, RESOLVED, RESOLVED, applySla",
            "RESOLVED, ASSIGNED, CLOSED, doCommit",
            "RESOLVED, CLOSED, ASSIGNED, doCommit"})
    void concurrentTransition_onlyWinnerIsPersisted(TicketStatus from, TicketStatus loserTo,
                                                    TicketStatus winnerTo, String thrownIn) {
        Long id = ticketIn(from);
        int historyCount = historyRows(id).size();
        Gate gate = updateGate.holdNextUpdate();
        Future<Ticket> loser = executor.submit(
                () -> UncheckedTransitions.apply(service, id, loserTo, "敗方", "loser"));
        gate.awaitReached();

        UncheckedTransitions.apply(service, id, winnerTo, "勝方", "winner");
        Map<String, Object> ticketAfterWinner = ticketRow(id);
        List<Map<String, Object>> historyAfterWinner = historyRows(id);
        List<Map<String, Object>> pausesAfterWinner = pauseRows(id);
        gate.release();
        Throwable failure = catchThrowable(() -> loser.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        assertThat(failure).cause().isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(stackMethodNames(failure.getCause())).contains(thrownIn);
        // 敗方的狀態、SLA 欄位、轉移歷程、停表歷程全部回滾
        assertThat(ticketRow(id)).isEqualTo(ticketAfterWinner);
        assertThat(ticketAfterWinner).containsEntry("STATUS", winnerTo.name());
        assertThat(historyRows(id)).isEqualTo(historyAfterWinner).hasSize(historyCount + 1);
        assertThat(historyAfterWinner).extracting(row -> row.get("CHANGED_BY"))
                .containsOnlyOnce("winner")
                .doesNotContain("loser");
        assertThat(pauseRows(id)).isEqualTo(pausesAfterWinner);
    }

    @ParameterizedTest(name = "{0}：敗方 -> {1}，勝方 -> {2}")
    @CsvSource({
            // commit 時衝突
            "RESOLVED, CLOSED, ASSIGNED",
            // Service 方法內 auto flush 時衝突
            "PENDING, RESOLVED, ASSIGNED"})
    void concurrentApiRequest_loserGets409(TicketStatus from, TicketStatus loserTo,
                                           TicketStatus winnerTo) throws Exception {
        Long id = ticketIn(from);
        int historyCount = historyRows(id).size();
        Gate gate = updateGate.holdNextUpdate();
        CompletableFuture<HttpResponse<String>> loser =
                client.sendAsync(request(id, loserTo), HttpResponse.BodyHandlers.ofString());
        gate.awaitReached();

        HttpResponse<String> winner = client.send(request(id, winnerTo), HttpResponse.BodyHandlers.ofString());
        gate.release();
        HttpResponse<String> response = loser.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertThat(winner.statusCode()).isEqualTo(200);
        assertConcurrentModification(response);
        assertThat(ticketRow(id)).containsEntry("STATUS", winnerTo.name());
        assertThat(historyRows(id)).hasSize(historyCount + 1);
    }

    /**
     * 資料庫以鎖衝突呈現（這裡是鎖等待逾時，於 commit 時拋出）：另一條連線持有工單列鎖直到收到回應為止。
     * 不用 auto flush 路徑測鎖逾時：H2 以 SQLTimeoutException 表示逾時，Hikari 會因此丟棄連線，
     * 使後續 rollback 失敗，這是 H2 的呈現方式。
     * 上面的案例在方法內拋出的路徑只涵蓋樂觀鎖例外；方法內拋出悲觀鎖例外的路徑未涵蓋。
     */
    @Test
    void apiRequestOnLockedRow_gets409AndRollsBack() throws Exception {
        // OPEN -> ASSIGNED 不能經 API 執行，改用同樣只更新工單並寫歷程的 RESOLVED -> CLOSED
        Long id = ticketIn(TicketStatus.RESOLVED);
        Map<String, Object> ticketBefore = ticketRow(id);
        List<Map<String, Object>> historyBefore = historyRows(id);
        List<Map<String, Object>> pausesBefore = pauseRows(id);

        HttpResponse<String> response;
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement lock =
                         blocker.prepareStatement("SELECT id FROM tickets WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, id);
                lock.executeQuery();
                response = client.send(request(id, TicketStatus.CLOSED), HttpResponse.BodyHandlers.ofString());
            } finally {
                blocker.rollback();
                blocker.setAutoCommit(true);
            }
        }

        assertConcurrentModification(response);
        assertThat(ticketRow(id)).isEqualTo(ticketBefore);
        assertThat(historyRows(id)).isEqualTo(historyBefore);
        assertThat(pauseRows(id)).isEqualTo(pausesBefore);
    }

    /**
     * 一次轉移的 version 增量。PENDING -> RESOLVED 會 flush 兩次（重算停表前的 auto flush 與 commit），
     * 因此加 2；其餘加 1。樂觀鎖只比對讀出時的版本，增量大小不影響衝突判定。
     */
    @ParameterizedTest(name = "{0} -> {1}：version +{2}")
    @CsvSource({
            "OPEN, ASSIGNED, 1",
            "ASSIGNED, PENDING, 1",
            "ASSIGNED, RESOLVED, 1",
            "PENDING, ASSIGNED, 1",
            "PENDING, RESOLVED, 2",
            "RESOLVED, ASSIGNED, 1",
            "RESOLVED, CLOSED, 1"})
    void transition_incrementsVersion(TicketStatus from, TicketStatus to, long increment) {
        Long id = ticketIn(from);
        long before = versionOf(id);

        Ticket result = UncheckedTransitions.apply(service, id, to, null, "engineer_a");

        assertThat(versionOf(id)).isEqualTo(before + increment);
        assertThat(result.getVersion()).isEqualTo(versionOf(id));
    }

    /** 停表資料錯誤不是併發衝突，不可轉成 409。 */
    @Test
    void pauseDataError_isNotReportedAsConflict() throws Exception {
        Long id = ticketIn(TicketStatus.PENDING);
        jdbcTemplate.update("DELETE FROM pause_histories WHERE ticket_id = ?", id);

        HttpResponse<String> response =
                client.send(request(id, TicketStatus.ASSIGNED), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("CONCURRENT_MODIFICATION");
    }

    private void assertConcurrentModification(HttpResponse<String> response) throws IOException {
        assertThat(response.statusCode()).isEqualTo(409);
        JsonNode body = objectMapper.readTree(response.body());
        List<String> fields = new ArrayList<>();
        body.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("code", "message");
        assertThat(body.get("code").asText()).isEqualTo("CONCURRENT_MODIFICATION");
        // 固定訊息：不夾帶框架例外原文（類別名稱、SQL、entity 名稱）
        assertThat(body.get("message").asText()).isEqualTo(EXPECTED_MESSAGE);
    }

    /** 經 Service 建立指定狀態的工單，停表紀錄與轉移歷程因此與狀態一致。 */
    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("併發測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId(TestTokens.SUBJECT);
        ticket.setAssigneeId(TestTokens.ENGINEER_ID);
        Long id = ticketRepository.save(ticket).getId();
        List<TicketStatus> path = switch (status) {
            case OPEN -> List.of();
            case ASSIGNED -> List.of(TicketStatus.ASSIGNED);
            case PENDING -> List.of(TicketStatus.ASSIGNED, TicketStatus.PENDING);
            case RESOLVED -> List.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED);
            case CLOSED -> List.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED, TicketStatus.CLOSED);
        };
        path.forEach(to -> UncheckedTransitions.apply(service, id, to, null, "seed"));
        return id;
    }

    private long versionOf(Long id) {
        return jdbcTemplate.queryForObject("SELECT version FROM tickets WHERE id = ?", Long.class, id);
    }

    // 以 JDBC 讀整列，任何欄位（含 version、updated_at 與全部 SLA 欄位）被敗方改動都會被比出來

    private Map<String, Object> ticketRow(Long id) {
        return jdbcTemplate.queryForMap("SELECT * FROM tickets WHERE id = ?", id);
    }

    private List<Map<String, Object>> historyRows(Long ticketId) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM status_transitions WHERE ticket_id = ? ORDER BY id", ticketId);
    }

    private List<Map<String, Object>> pauseRows(Long ticketId) {
        return jdbcTemplate.queryForList(
                "SELECT * FROM pause_histories WHERE ticket_id = ? ORDER BY id", ticketId);
    }

    private static List<String> stackMethodNames(Throwable thrown) {
        List<String> names = new ArrayList<>();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            for (StackTraceElement element : t.getStackTrace()) {
                names.add(element.getMethodName());
            }
        }
        return names;
    }

    private HttpRequest request(Long id, TicketStatus to) {
        return HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/api/tickets/" + id + "/transition"))
                .header("Content-Type", "application/json")
                .header("Authorization", TestTokens.bearer())
                .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                .PUT(HttpRequest.BodyPublishers.ofString("{\"toStatus\":\"" + to + "\"}"))
                .build();
    }

    /** 一次性的攔截點。 */
    static class Gate {

        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        void awaitReached() {
            await(reached);
        }

        void release() {
            released.countDown();
        }

        private void block() {
            reached.countDown();
            await(released);
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("等待併發交錯點逾時");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /** 攔住下一個即將送出的 tickets 更新（只攔一次，之後的更新照常通過）；SQL 不做任何修改。 */
    static class TicketUpdateGate implements StatementInspector {

        private final transient AtomicReference<Gate> pending = new AtomicReference<>();
        private transient volatile Gate last;

        Gate holdNextUpdate() {
            Gate gate = new Gate();
            last = gate;
            pending.set(gate);
            return gate;
        }

        void releaseAll() {
            pending.set(null);
            if (last != null) {
                last.release();
            }
        }

        @Override
        public String inspect(String sql) {
            // 設定檔開啟 format_sql 時 SQL 會換行，先壓成單一空白再比對
            if (sql.strip().replaceAll("\\s+", " ").startsWith("update tickets ")) {
                Gate gate = pending.getAndSet(null);
                if (gate != null) {
                    gate.block();
                }
            }
            return sql;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GateConfig {

        @Bean
        TicketUpdateGate ticketUpdateGate() {
            return new TicketUpdateGate();
        }

        @Bean
        HibernatePropertiesCustomizer ticketUpdateGateCustomizer(TicketUpdateGate gate) {
            return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, gate);
        }
    }
}
