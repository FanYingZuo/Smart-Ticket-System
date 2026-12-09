package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.exception.TicketDataInconsistencyException;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 7 天自動結案的 Service 層單元測試：不連資料庫，驗證呼叫方式、單張失敗隔離與排程入口不丟例外。 */
class ResolvedTicketAutoCloserUnitTest {

    /** Taipei 當地 2026-12-09 10:00:00.123456789（奈秒不可進入查詢條件）。 */
    private static final Instant NOW = Instant.parse("2026-12-09T02:00:00.123456789Z");

    private final TicketRepository ticketRepository = mock(TicketRepository.class);
    private final TicketTransitionService transitionService = mock(TicketTransitionService.class);
    private final Clock clock = Clock.fixed(NOW, BusinessTimeZone.ZONE);
    private final ResolvedTicketAutoCloser closer =
            new ResolvedTicketAutoCloser(ticketRepository, transitionService, clock);

    private ListAppender<ILoggingEvent> logAppender;
    private Logger closerLogger;

    @BeforeEach
    void setUp() {
        closerLogger = (Logger) LoggerFactory.getLogger(ResolvedTicketAutoCloser.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        closerLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        closerLogger.detachAppender(logAppender);
    }

    /** 查詢條件由注入的 Clock 決定：現在（Asia/Taipei、截到微秒）減 168 小時。 */
    @Test
    void cutoffIsNowMinus168Hours_inTaipeiLocalTime_truncatedToMicros() {
        when(ticketRepository.findAutoCloseCandidateIds(any())).thenReturn(List.of());

        closer.closeExpiredResolved();

        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(ticketRepository).findAutoCloseCandidateIds(cutoff.capture());
        assertThat(cutoff.getValue()).isEqualTo(LocalDateTime.of(2026, 12, 2, 10, 0, 0, 123_456_000));
    }

    @Test
    void closesEachCandidateInOrder_withClosedSystemAndFixedReason() {
        when(ticketRepository.findAutoCloseCandidateIds(any())).thenReturn(List.of(3L, 1L, 2L));

        assertThat(closer.closeExpiredResolved()).isEqualTo(3);

        InOrder order = inOrder(transitionService);
        for (long id : List.of(3L, 1L, 2L)) {
            order.verify(transitionService).transitionWithoutPermissionCheck(
                    id, TicketStatus.CLOSED, "Resolved 超過 7 天自動結案", "SYSTEM");
        }
    }

    @Test
    void noCandidates_doesNothingAndLogsNothing() {
        when(ticketRepository.findAutoCloseCandidateIds(any())).thenReturn(List.of());

        assertThat(closer.closeExpiredResolved()).isZero();

        verify(transitionService, never()).transitionWithoutPermissionCheck(any(), any(), any(), any());
        assertThat(logAppender.list).isEmpty();
    }

    /** 各種失敗（樂觀鎖衝突、非法轉移、資料不一致、其他）都只影響該張：記 ERROR 後繼續，已成功的不受影響。 */
    @Test
    void anyPerTicketFailure_isLoggedByTypeOnly_andTheRestContinue() {
        when(ticketRepository.findAutoCloseCandidateIds(any())).thenReturn(List.of(1L, 2L, 3L, 4L, 5L));
        doThrow(new ObjectOptimisticLockingFailureException(Ticket.class, 1L)).when(transitionService)
                .transitionWithoutPermissionCheck(eq(1L), any(), any(), any());
        // 掃描後、處理前使用者剛好先結案：非法轉移，依規格同樣只記 ERROR
        doThrow(new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION, "秘密細節-不得進入 log"))
                .when(transitionService).transitionWithoutPermissionCheck(eq(3L), any(), any(), any());
        doThrow(new TicketDataInconsistencyException("秘密細節-不得進入 log"))
                .when(transitionService).transitionWithoutPermissionCheck(eq(4L), any(), any(), any());

        assertThat(closer.closeExpiredResolved()).isEqualTo(2);

        verify(transitionService).transitionWithoutPermissionCheck(eq(2L), any(), any(), any());
        verify(transitionService).transitionWithoutPermissionCheck(eq(5L), any(), any(), any());
        List<String> errors = logAppender.list.stream().filter(e -> e.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(errors).hasSize(3);
        assertThat(errors.get(0)).contains("ticketId=1").contains("ObjectOptimisticLockingFailureException");
        assertThat(errors.get(1)).contains("ticketId=3").contains("BusinessException");
        assertThat(errors.get(2)).contains("ticketId=4").contains("TicketDataInconsistencyException");
        assertThat(errors).noneMatch(message -> message.contains("秘密細節"));
        assertThat(logAppender.list).filteredOn(e -> e.getLevel() == Level.ERROR)
                .allSatisfy(entry -> assertThat(entry.getThrowableProxy()).isNull());
        assertThat(logAppender.list).filteredOn(e -> e.getLevel() == Level.INFO).singleElement()
                .satisfies(entry -> assertThat(entry.getFormattedMessage()).contains("待結案 5 張").contains("成功 2 張"));
    }

    /** 排程入口：整個掃描失敗（例如資料庫暫時連不上）只記 ERROR 與例外類型，不往外丟，下一輪照常。 */
    @Test
    void runScheduled_neverThrows_whenScanFails_andNextRoundWorks() {
        when(ticketRepository.findAutoCloseCandidateIds(any()))
                .thenThrow(new DataAccessResourceFailureException("jdbc:mysql://secret-host:3306/ticket_db"))
                .thenReturn(List.of(7L));

        assertThatCode(closer::runScheduled).doesNotThrowAnyException();

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.ERROR);
            assertThat(entry.getFormattedMessage()).contains("DataAccessResourceFailureException")
                    .doesNotContain("secret-host");
            assertThat(entry.getThrowableProxy()).isNull();
        });
        verify(transitionService, never()).transitionWithoutPermissionCheck(any(), any(), any(), any());

        closer.runScheduled();

        verify(transitionService).transitionWithoutPermissionCheck(
                7L, TicketStatus.CLOSED, "Resolved 超過 7 天自動結案", "SYSTEM");
    }

    /** 直接呼叫掃描方法時，候選查詢失敗會往外丟（由排程入口接住），不被靜默吞掉。 */
    @Test
    void closeExpiredResolved_propagatesScanFailure() {
        when(ticketRepository.findAutoCloseCandidateIds(any()))
                .thenThrow(new DataAccessResourceFailureException("連不上"));

        assertThatThrownBy(closer::closeExpiredResolved).isInstanceOf(DataAccessResourceFailureException.class);
    }
}
