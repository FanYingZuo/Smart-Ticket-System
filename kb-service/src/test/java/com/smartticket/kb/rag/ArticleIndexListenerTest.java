package com.smartticket.kb.rag;

import com.smartticket.kb.service.ArticleIndexEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/** 監聽器不得讓索引的例外影響文章 API 的回應（architecture.md 5.1「失敗處理」）。 */
@ExtendWith(OutputCaptureExtension.class)
class ArticleIndexListenerTest {

    @Test
    void unexpectedFailureIsLoggedAndNeverPropagates(CapturedOutput output) {
        KbIndexService indexService = mock(KbIndexService.class);
        ArticleIndexEvent event = ArticleIndexEvent.deleted(12L);
        doThrow(new IllegalStateException("程式錯誤")).when(indexService).sync(event);
        ArticleIndexListener listener = new ArticleIndexListener(indexService);

        assertThatNoException().isThrownBy(() -> listener.onArticleChanged(event));
        assertThat(output).contains("ERROR").contains("article=12").contains("type=UNKNOWN");
    }
}
