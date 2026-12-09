package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketClosedEvent;
import com.smartticket.ticket.event.TicketStatusChangedEvent;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 7 天自動結案（architecture.md 3.2）：真實的交易與資料庫（H2），時間由測試用 Clock 控制，不需等待 7 天。
 * 刻意不加 @Transactional：讓每張工單的交易實際 commit / rollback，再從資料庫讀回驗證。
 * 工單一律經由 Service 走到 RESOLVED，歷程與時間與正式流程一致。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({TicketTransitionServiceTest.ClockTestConfig.class, TicketTransitionEventTest.RecordingConfig.class})
class ResolvedTicketAutoCloserTest {

    /** 第一張工單轉為 Resolved 的時間（微秒精度，與資料庫保存的精度一致）。 */
    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 1, 10, 0, 0, 123_456_000);

    private static final String TITLE = "自動結案測試工單標題";
    private static final String DESCRIPTION = "自動結案測試工單描述";

    @Autowired
    private ResolvedTicketAutoCloser closer;

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @Autowired
    private TicketTransitionEventTest.RecordingPublisher publisher;

    private ListAppender<ILoggingEvent> logAppender;
    private Logger closerLogger;

    @BeforeEach
    void setUp() {
        MDC.clear();
        ticketRepository.deleteAll();
        clock.set(T);
        publisher.reset();
        closerLogger = (Logger) LoggerFactory.getLogger(ResolvedTicketAutoCloser.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        closerLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        closerLogger.detachAppender(logAppender);
        MDC.clear();
    }

    // ---- 邊界：嚴格大於 168 小時 ----

    @Test
    void exactly168HoursAfterResolved_isNotClosed() {
        Long id = resolvedAt(T, "已修復");
        publisher.reset();
        clock.set(T.plusHours(168));

        assertThat(closer.closeExpiredResolved()).isZero();

        assertThat(statusOf(id)).isEqualTo(TicketStatus.RESOLVED);
        assertThat(histories(id)).hasSize(1);
        assertThat(publisher.events).isEmpty();
        assertThat(publisher.closedEvents).isEmpty();
        // 沒有候選就不記 log
        assertThat(logAppender.list).isEmpty();
    }

    @Test
    void oneMicrosecondOver168Hours_isClosed() {
        Long id = resolvedAt(T, "已修復");
        clock.set(T.plusHours(168).plus(1, ChronoUnit.MICROS));

        assertThat(closer.closeExpiredResolved()).isEqualTo(1);

        assertThat(statusOf(id)).isEqualTo(TicketStatus.CLOSED);
    }

    /** 時鐘精度高於資料庫時（奈秒）：與重開期限相同，截到微秒後再比較，同一個瞬間仍視為剛好 168 小時。 */
    @Test
    void boundaryIsStableWithSubMicrosecondClock() {
        Long id = resolvedAt(T, "已修復");

        clock.set(T.plusHours(168).plusNanos(900));
        assertThat(closer.closeExpiredResolved()).isZero();
        assertThat(statusOf(id)).isEqualTo(TicketStatus.RESOLVED);

        clock.set(T.plusHours(168).plusNanos(1_900));
        assertThat(closer.closeExpiredResolved()).isEqualTo(1);
        assertThat(statusOf(id)).isEqualTo(TicketStatus.CLOSED);
    }

    /** 自動結案與重開期限共用同一個邊界：能重開的就不關閉，不能重開的就關閉。 */
    @Test
    void boundaryMatchesReopenWindow_exactlyOnTheSameInstants() {
        Long atBoundary = resolvedAt(T, "甲");
        Long overBoundary = resolvedAt(T, "乙");

        // 剛好 168 小時：不關閉，且仍可重開
        clock.set(T.plusHours(168));
        assertThat(closer.closeExpiredResolved()).isZero();
        service.transitionWithoutPermissionCheck(atBoundary, TicketStatus.ASSIGNED, "問題復發", "engineer_a");
        assertThat(statusOf(atBoundary)).isEqualTo(TicketStatus.ASSIGNED);

        // 多一微秒：不能重開，也被關閉
        clock.set(T.plusHours(168).plus(1, ChronoUnit.MICROS));
        BusinessException rejected = catchThrowableOfType(() -> service.transitionWithoutPermissionCheck(
                overBoundary, TicketStatus.ASSIGNED, null, "engineer_a"), BusinessException.class);
        assertThat(rejected).isNotNull();
        assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.REOPEN_WINDOW_EXPIRED);
        assertThat(closer.closeExpiredResolved()).isEqualTo(1);
        assertThat(statusOf(overBoundary)).isEqualTo(TicketStatus.CLOSED);
        // 已重開的那張不是 RESOLVED，不受影響
        assertThat(statusOf(atBoundary)).isEqualTo(TicketStatus.ASSIGNED);
    }

    /** 重開後再次 Resolved：以最近一次的 Resolved 時間起算，不能拿較早那筆。 */
    @Test
    void usesLatestResolvedTime_afterReopenedAndResolvedAgain() {
        Long id = resolvedAt(T, "第一次解法");
        clock.set(T.plusHours(100));
        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, "客戶不滿意", "engineer_a");
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, "第二次解法", "engineer_a");
        publisher.reset();

        // 距第一次 Resolved 已 170 小時，距最近一次只有 70 小時
        clock.set(T.plusHours(170));
        assertThat(closer.closeExpiredResolved()).isZero();
        // 距最近一次剛好 168 小時
        clock.set(T.plusHours(100 + 168));
        assertThat(closer.closeExpiredResolved()).isZero();
        assertThat(statusOf(id)).isEqualTo(TicketStatus.RESOLVED);

        clock.set(T.plusHours(100 + 168).plus(1, ChronoUnit.MICROS));
        assertThat(closer.closeExpiredResolved()).isEqualTo(1);

        assertThat(statusOf(id)).isEqualTo(TicketStatus.CLOSED);
        assertThat(publisher.closedEvents).singleElement()
                .satisfies(event -> assertThat(event.resolution()).isEqualTo("第二次解法"));
    }

    @Test
    void ticketsNotInResolved_areNeverTouched() {
        Long reopened = resolvedAt(T, "甲");
        clock.set(T.plusHours(1));
        service.transitionWithoutPermissionCheck(reopened, TicketStatus.ASSIGNED, "復發", "engineer_a");
        Long alreadyClosed = resolvedAt(T, "乙");
        service.transitionWithoutPermissionCheck(alreadyClosed, TicketStatus.CLOSED, "開單人確認", "requester_a");
        publisher.reset();

        clock.set(T.plusDays(30));
        assertThat(closer.closeExpiredResolved()).isZero();

        assertThat(statusOf(reopened)).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(statusOf(alreadyClosed)).isEqualTo(TicketStatus.CLOSED);
        assertThat(publisher.events).isEmpty();
        assertThat(publisher.closedEvents).isEmpty();
    }

    // ---- 轉移內容 ----

    @Test
    void closesWithSystemAndFixedReason_atScanTime() {
        Long id = resolvedAt(T, "已更換網路線");
        Ticket resolved = ticketRepository.findById(id).orElseThrow();
        LocalDateTime scanAt = T.plusHours(168).plusMinutes(7).plusNanos(321_987_654);
        clock.set(scanAt);

        closer.closeExpiredResolved();

        List<StatusTransition> histories = histories(id);
        assertThat(histories).hasSize(2);
        StatusTransition written = histories.get(1);
        assertThat(written.getFromStatus()).isEqualTo(TicketStatus.RESOLVED);
        assertThat(written.getToStatus()).isEqualTo(TicketStatus.CLOSED);
        assertThat(written.getChangedBy()).isEqualTo("SYSTEM");
        assertThat(written.getReason()).isEqualTo("Resolved 超過 7 天自動結案");
        assertThat(written.getChangedAt()).isEqualTo(scanAt.truncatedTo(ChronoUnit.MICROS));
        Ticket closed = ticketRepository.findById(id).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(TicketStatus.CLOSED);
        // 結案不重算 SLA：Resolved 時寫入的結果保持不變
        assertThat(closed.getResolvedAt()).isEqualTo(resolved.getResolvedAt());
        assertThat(closed.getResolutionBreached()).isEqualTo(resolved.getResolutionBreached());
    }

    /** 由舊到新逐張處理；Resolved 時間相同時依 id 由小到大。以事件的發布順序（提交順序）觀察。 */
    @Test
    void processesOldestResolvedFirst_andTiesById() {
        Long newest = resolvedAt(T.plusHours(2), "丙");
        Long oldest = resolvedAt(T, "甲");
        Long tieFirst = resolvedAt(T.plusHours(1), "乙1");
        Long tieSecond = resolvedAt(T.plusHours(1), "乙2");
        publisher.reset();
        clock.set(T.plusHours(2).plusHours(168).plusSeconds(1));

        assertThat(closer.closeExpiredResolved()).isEqualTo(4);

        assertThat(publisher.events).extracting(TicketStatusChangedEvent::ticketId)
                .containsExactly(oldest, tieFirst, tieSecond, newest);
        assertThat(publisher.closedEvents).extracting(TicketClosedEvent::ticketId)
                .containsExactly(oldest, tieFirst, tieSecond, newest);
    }

    @Test
    void secondScan_doesNotCloseOrPublishAgain() {
        resolvedAt(T, "已修復");
        clock.set(T.plusHours(169));
        assertThat(closer.closeExpiredResolved()).isEqualTo(1);
        publisher.reset();
        logAppender.list.clear();

        assertThat(closer.closeExpiredResolved()).isZero();

        assertThat(publisher.events).isEmpty();
        assertThat(publisher.closedEvents).isEmpty();
        assertThat(logAppender.list).isEmpty();
    }

    // ---- 事件 ----

    /**
     * ticket.status.changed 與 ticket.closed 各發布一次：提交之後才發布；沒有請求，requestId 為 null；
     * 快照 version 為提交後的值；resolution 為最後一次轉為 RESOLVED 的原因。
     */
    @Test
    void publishesStatusChangedAndClosedOnce_afterCommit_withNullRequestId() {
        Long id = resolvedAt(T, "已更換網路線");
        long versionBefore = ticketRepository.findById(id).orElseThrow().getVersion();
        publisher.reset();
        LocalDateTime scanAt = T.plusHours(169);
        clock.set(scanAt);
        // 排程執行緒沒有請求，也就沒有 request id
        assertThat(MDC.get("requestId")).isNull();

        closer.closeExpiredResolved();

        Ticket committed = ticketRepository.findById(id).orElseThrow();
        assertThat(publisher.events).singleElement().satisfies(event -> {
            assertThat(UUID.fromString(event.eventId())).isNotNull();
            assertThat(event.ticketId()).isEqualTo(id);
            assertThat(event.fromStatus()).isEqualTo(TicketStatus.RESOLVED);
            assertThat(event.toStatus()).isEqualTo(TicketStatus.CLOSED);
            assertThat(event.changedBy()).isEqualTo("SYSTEM");
            assertThat(event.changedAt()).isEqualTo(scanAt.truncatedTo(ChronoUnit.MICROS));
            assertThat(event.requestId()).isNull();
            assertThat(event.ticket().status()).isEqualTo(TicketStatus.CLOSED);
            // 提交後的版本：比交易前大，且等於資料庫目前的值
            assertThat(event.ticket().version()).isGreaterThan(versionBefore).isEqualTo(committed.getVersion());
        });
        assertThat(publisher.closedEvents).singleElement().satisfies(event -> {
            assertThat(UUID.fromString(event.eventId())).isNotNull();
            assertThat(event.ticketId()).isEqualTo(id);
            assertThat(event.title()).isEqualTo(TITLE);
            assertThat(event.description()).isEqualTo(DESCRIPTION);
            assertThat(event.category()).isEqualTo("NETWORK");
            assertThat(event.priority()).isEqualTo(Priority.P2);
            assertThat(event.resolution()).isEqualTo("已更換網路線");
            assertThat(event.closedAt()).isEqualTo(scanAt.truncatedTo(ChronoUnit.MICROS));
            assertThat(event.requestId()).isNull();
        });
        // 發布當下，另一條連線（只看得到已 commit 的資料）已讀得到 CLOSED 與兩筆歷程
        assertThat(publisher.statusSeenByOtherConnection).isEqualTo("CLOSED");
        assertThat(publisher.historyCountSeenByOtherConnection).isEqualTo(2);
    }

    /** 掃描不碰 MDC：執行緒上不會留下任何項目，也就不會把 request id 帶給下一個工作。 */
    @Test
    void scan_leavesNoMdcOnThread() {
        resolvedAt(T, "已修復");
        clock.set(T.plusHours(169));

        closer.closeExpiredResolved();

        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    // ---- log ----

    @Test
    void logsOneInfoSummaryWithCounts_andNoTicketContent() {
        resolvedAt(T, "已修復甲");
        resolvedAt(T.plusHours(1), "已修復乙");
        clock.set(T.plusDays(9));

        closer.closeExpiredResolved();

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.INFO);
            assertThat(entry.getFormattedMessage()).contains("待結案 2 張").contains("成功 2 張")
                    .doesNotContain(TITLE).doesNotContain(DESCRIPTION).doesNotContain("已修復");
        });
    }

    // ---- 單張失敗 ----

    /**
     * 中間那張在提交時被資料庫拒絕：只該張回滾（狀態與歷程都不留下半套）、不發布事件、記一行 ERROR，
     * 其餘仍結案；問題排除後下一輪再試即可結案。
     * 這同時證明 package-private 的 {@code @Transactional} 經由代理確實生效：歷程是先寫入的，
     * 若沒有交易，歷程會留下來。
     */
    @Test
    void singleFailure_rollsBackThatTicketOnly_logsError_andContinues() {
        Long first = resolvedAt(T, "甲");
        Long bad = resolvedAt(T.plusHours(1), "乙");
        Long third = resolvedAt(T.plusHours(2), "丙");
        publisher.reset();
        clock.set(T.plusHours(2).plusHours(168).plusSeconds(1));
        jdbcTemplate.execute("ALTER TABLE tickets ADD CONSTRAINT test_reject_auto_close "
                + "CHECK (id <> " + bad + " OR status <> 'CLOSED')");
        int closed;
        try {
            closed = closer.closeExpiredResolved();
        } finally {
            jdbcTemplate.execute("ALTER TABLE tickets DROP CONSTRAINT test_reject_auto_close");
        }

        assertThat(closed).isEqualTo(2);
        assertThat(statusOf(first)).isEqualTo(TicketStatus.CLOSED);
        assertThat(statusOf(third)).isEqualTo(TicketStatus.CLOSED);
        // 失敗的那張整張回滾：仍是 RESOLVED，歷程只有 Resolved 那一筆
        assertThat(statusOf(bad)).isEqualTo(TicketStatus.RESOLVED);
        assertThat(histories(bad)).singleElement()
                .satisfies(h -> assertThat(h.getToStatus()).isEqualTo(TicketStatus.RESOLVED));
        // 已成功的不受影響，失敗的不發布任何事件
        assertThat(publisher.events).extracting(TicketStatusChangedEvent::ticketId).containsExactly(first, third);
        assertThat(publisher.closedEvents).extracting(TicketClosedEvent::ticketId).containsExactly(first, third);

        List<ILoggingEvent> errors = logAppender.list.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
        assertThat(errors).singleElement().satisfies(entry -> {
            assertThat(entry.getFormattedMessage()).contains("ticketId=" + bad).containsPattern("例外類型=\\w+Exception")
                    .doesNotContain(TITLE).doesNotContain(DESCRIPTION).doesNotContain("test_reject_auto_close");
            assertThat(entry.getThrowableProxy()).isNull();
        });
        assertThat(logAppender.list).filteredOn(e -> e.getLevel() == Level.INFO).singleElement()
                .satisfies(entry -> assertThat(entry.getFormattedMessage()).contains("待結案 3 張").contains("成功 2 張"));

        // 下次排程再試：問題排除後結案成功
        publisher.reset();
        assertThat(closer.closeExpiredResolved()).isEqualTo(1);
        assertThat(statusOf(bad)).isEqualTo(TicketStatus.CLOSED);
        assertThat(publisher.closedEvents).extracting(TicketClosedEvent::ticketId).containsExactly(bad);
    }

    /**
     * 與使用者重開同時發生：重開的交易已讀取工單（剛好 168 小時，合法）但尚未提交，這時排程（已超過期限）先提交結案。
     * 樂觀鎖使重開在提交時失敗，不會兩者都成功；重開的歷程與事件都不留下。
     */
    @Test
    void concurrentUserReopen_andAutoClose_optimisticLockDecides_onlyOneSucceeds() {
        Long id = resolvedAt(T, "已修復");
        publisher.reset();
        clock.set(T.plusHours(168));

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, "問題復發", "engineer_a");
            // 重開尚未提交時，時間已多過一微秒，排程在另一條連線先完成結案
            clock.set(T.plusHours(168).plus(1, ChronoUnit.MICROS));
            assertThat(inAnotherThread(closer::closeExpiredResolved)).isEqualTo(1);
        })).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        assertThat(statusOf(id)).isEqualTo(TicketStatus.CLOSED);
        assertThat(histories(id)).extracting(StatusTransition::getToStatus)
                .containsExactly(TicketStatus.RESOLVED, TicketStatus.CLOSED);
        assertThat(publisher.events).singleElement()
                .satisfies(event -> assertThat(event.toStatus()).isEqualTo(TicketStatus.CLOSED));
        assertThat(publisher.closedEvents).hasSize(1);
    }

    // ---- 輔助方法 ----

    /** 經 Service 建立工單並於指定時間轉為 RESOLVED，歷程的 changed_at 即為該時間；之後的時鐘由呼叫端自行設定。 */
    private Long resolvedAt(LocalDateTime resolvedAt, String resolutionReason) {
        Ticket ticket = new Ticket();
        ticket.setTitle(TITLE);
        ticket.setDescription(DESCRIPTION);
        ticket.setCategory("NETWORK");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(TicketStatus.ASSIGNED);
        ticket.setCreatedAt(resolvedAt.minusHours(2));
        Long id = ticketRepository.save(ticket).getId();
        clock.set(resolvedAt);
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, resolutionReason, "engineer_a");
        return id;
    }

    private TicketStatus statusOf(Long id) {
        return ticketRepository.findById(id).orElseThrow().getStatus();
    }

    private List<StatusTransition> histories(Long ticketId) {
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAscIdAsc(ticketId);
    }

    /** 在另一條執行緒（另一條資料庫連線、沒有目前交易）執行，有逾時上限。 */
    private static <R> R inAnotherThread(java.util.function.Supplier<R> action) {
        try {
            return CompletableFuture.supplyAsync(action).get(15, TimeUnit.SECONDS);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
