package com.smartticket.kb.rag;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 啟動補索引的重試與時限（architecture.md 5.1「啟動時補索引」）。 */
@ExtendWith(OutputCaptureExtension.class)
class StartupBackfillTest {

    private final KbIndexService indexService = mock(KbIndexService.class);
    private final KbProperties properties = new KbProperties();

    private StartupBackfill backfill() {
        return new StartupBackfill(indexService, properties);
    }

    @Test
    void retriesWhileChromaIsNotReadyThenStops() {
        when(indexService.backfillIfEmpty())
                .thenThrow(new VectorStoreException("尚未就緒", null))
                .thenThrow(new VectorStoreException("尚未就緒", null))
                .thenReturn(true);

        backfill().runWithRetry(Duration.ofMillis(1), Duration.ofSeconds(5));

        verify(indexService, times(3)).backfillIfEmpty();
    }

    @Test
    void givesUpAfterMaxWaitWithErrorLogAndPointsToAdminReindex(CapturedOutput output) {
        when(indexService.backfillIfEmpty()).thenThrow(new VectorStoreException("尚未就緒", null));

        backfill().runWithRetry(Duration.ofMillis(5), Duration.ofMillis(50));

        verify(indexService, atLeast(2)).backfillIfEmpty();
        assertThat(output).contains("ERROR").contains("POST /api/kb/reindex");
    }

    @Test
    void runsInBackgroundWhenEnabled() {
        properties.getIndex().setBackfillEnabled(true);
        StartupBackfill backfill = backfill();

        backfill.startInBackground();

        verify(indexService, timeout(2000)).backfillIfEmpty();
    }

    @Test
    void doesNothingWhenDisabled() {
        properties.getIndex().setBackfillEnabled(false);

        backfill().startInBackground();

        verifyNoInteractions(indexService);
    }
}
