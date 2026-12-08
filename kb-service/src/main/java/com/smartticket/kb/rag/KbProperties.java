package com.smartticket.kb.rag;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 知識庫索引與 Chroma 的設定（architecture.md 5.1）。預設值對應本機開發；compose 內由環境變數覆寫。
 * 實際值放在 config/application.yml。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "kb")
public class KbProperties {

    private final Chroma chroma = new Chroma();
    private final Index index = new Index();

    @Getter
    @Setter
    public static class Chroma {
        /** 位址，環境變數 CHROMA_URL */
        private String url = "http://localhost:8000";
        /** 固定值；本系統只用 Chroma 預設的 tenant 與 database */
        private String tenant = "default_tenant";
        private String database = "default_database";
    }

    @Getter
    @Setter
    public static class Index {
        /** 每段的 token 數（TokenTextSplitter） */
        private int chunkSize = 800;
        /** 啟動時若沒有文章向量就補索引；測試設為 false */
        private boolean backfillEnabled = true;
        /** 補索引遇到 Chroma 未就緒時的重試間隔 */
        private Duration backfillRetryInterval = Duration.ofSeconds(10);
        /** 補索引重試的總時限，超過仍失敗就記 ERROR */
        private Duration backfillMaxWait = Duration.ofMinutes(5);
    }
}
