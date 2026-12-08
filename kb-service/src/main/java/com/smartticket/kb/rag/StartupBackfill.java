package com.smartticket.kb.rag;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 啟動時的補索引（architecture.md 5.1「啟動時補索引」）。在背景執行，不擋啟動。
 * 向量庫未就緒時依設定的間隔重試，超過總時限仍失敗就記 ERROR，之後由 ADMIN 以補索引修復。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class StartupBackfill {

    private final KbIndexService kbIndexService;
    private final KbProperties properties;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "kb-index-backfill");
        thread.setDaemon(true);
        return thread;
    });

    @EventListener(ApplicationReadyEvent.class)
    void startInBackground() {
        KbProperties.Index index = properties.getIndex();
        if (!index.isBackfillEnabled()) {
            log.info("啟動補索引已停用");
            return;
        }
        executor.execute(() -> runWithRetry(index.getBackfillRetryInterval(), index.getBackfillMaxWait()));
    }

    /** 重試直到成功、或超過 maxWait；每次嘗試都以向量庫的狀態為準。 */
    void runWithRetry(Duration retryInterval, Duration maxWait) {
        long deadline = System.nanoTime() + maxWait.toNanos();
        while (true) {
            try {
                if (kbIndexService.backfillIfEmpty()) {
                    log.info("啟動補索引完成");
                } else {
                    log.info("知識庫向量已存在，略過啟動補索引");
                }
                return;
            } catch (VectorStoreException e) {
                if (System.nanoTime() - deadline >= 0) {
                    log.error("啟動補索引在 {} 內仍失敗（type=CHROMA），請由 ADMIN 呼叫 POST /api/kb/reindex 修復",
                            maxWait);
                    return;
                }
                log.warn("向量庫尚未就緒，{} 後重試啟動補索引", retryInterval);
                try {
                    Thread.sleep(retryInterval.toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
