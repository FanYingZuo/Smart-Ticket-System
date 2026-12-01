package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.WorkClosure;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.WorkClosureRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * 同一筆臨時停班的併發取消。交錯方式固定：第一個取消已更新資料但尚未 commit 時，第二個取消才開始，
 * 確認它在資料庫上等待第一個交易的列鎖後才放行。各等待的逾時只用來避免測試卡死。
 * 以 H2 驗證；MySQL InnoDB 上的併發行為未實測。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class WorkClosureCancelConcurrencyTest {

    private static final long TIMEOUT_SECONDS = 20;

    @Autowired
    private WorkClosureService service;

    @Autowired
    private WorkClosureRepository repository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        executor = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        executor.shutdown();
        assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        repository.deleteAll();
    }

    @Test
    void concurrentCancel_onlyFirstSucceedsAndIsNotOverwritten() throws Exception {
        Long id = service.register(LocalDateTime.parse("2026-12-01T13:00"),
                LocalDateTime.parse("2026-12-01T18:00"), "颱風停班", admin("creator")).getId();
        CountDownLatch firstUpdated = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        Future<?> first = executor.submit(() -> transactionTemplate.executeWithoutResult(status -> {
            service.cancel(id, admin("first"));
            firstUpdated.countDown();
            await(releaseFirst);
        }));
        Future<WorkClosure> second;
        try {
            await(firstUpdated);
            second = executor.submit(() -> service.cancel(id, admin("second")));
            awaitBlockedSession();
        } finally {
            releaseFirst.countDown();
        }

        first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        Throwable failure = catchThrowable(() -> second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        assertThat(failure).cause().isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.WORK_CLOSURE_ALREADY_CANCELLED));
        assertThat(repository.findById(id).orElseThrow().getCancelledBy()).isEqualTo("first");
    }

    private void awaitBlockedSession() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",
                Integer.class) == 0) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("第二個取消沒有在資料庫上等待列鎖");
            }
            Thread.onSpinWait();
        }
    }

    private static TicketCaller admin(String username) {
        return new TicketCaller(username + "-id", username, Set.of("ADMIN"), null);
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
