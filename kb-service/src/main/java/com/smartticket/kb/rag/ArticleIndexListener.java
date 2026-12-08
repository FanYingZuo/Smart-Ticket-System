package com.smartticket.kb.rag;

import com.smartticket.kb.service.ArticleIndexEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 文章的資料庫交易提交後才同步索引，交易回滾時不寫入向量（architecture.md 5.1「同步時機」）。
 * 同步在同一個請求的執行緒內完成，回應送出前已結束。fallbackExecution 讓沒有交易的呼叫也會同步。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ArticleIndexListener {

    private final KbIndexService kbIndexService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onArticleChanged(ArticleIndexEvent event) {
        // KbIndexService.sync 已吸收所有失敗；這裡再擋一層，確保任何例外都不會影響文章 API 的回應
        try {
            kbIndexService.sync(event);
        } catch (RuntimeException e) {
            log.error("知識庫索引失敗：article={}, operation={}, type=UNKNOWN", event.articleId(),
                    event.operation());
        }
    }
}
