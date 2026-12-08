package com.smartticket.kb.entity;

import com.smartticket.kb.config.JpaAuditingConfig;
import com.smartticket.kb.repository.ArticleRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * articles.created_at、updated_at 由 JPA Auditing 維護（architecture.md 第 10 節），
 * 時間固定取 Asia/Taipei，即使 JVM 預設時區為 UTC 也一致（log.md #29）。
 */
@DataJpaTest
@Import(JpaAuditingConfig.class)
class ArticleAuditingTest {

    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

    @Autowired
    private ArticleRepository articleRepository;

    @Autowired
    private EntityManager em;

    private TimeZone originalDefault;

    @BeforeEach
    void useUtcAsJvmDefault() {
        originalDefault = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @AfterEach
    void restoreJvmDefault() {
        TimeZone.setDefault(originalDefault);
    }

    @Test
    void insert_setsCreatedAtAndUpdatedAtToTheSameAsiaTaipeiTime() {
        Article saved = articleRepository.saveAndFlush(newArticle("初版"));
        em.clear();

        Article reloaded = articleRepository.findById(saved.getId()).orElseThrow();
        assertCloseToTaipeiNow(reloaded.getCreatedAt());
        assertThat(reloaded.getUpdatedAt()).isEqualTo(reloaded.getCreatedAt());
        assertThat(reloaded.getCreatedAt().getNano() % 1_000).isZero();
    }

    @Test
    void update_refreshesUpdatedAt_andNeverChangesCreatedAt() throws InterruptedException {
        Article created = articleRepository.saveAndFlush(newArticle("初版"));
        em.clear();
        Article before = articleRepository.findById(created.getId()).orElseThrow();
        LocalDateTime createdAt = before.getCreatedAt();
        LocalDateTime createdUpdatedAt = before.getUpdatedAt();
        em.clear();
        Thread.sleep(20);

        Article managed = articleRepository.findById(created.getId()).orElseThrow();
        managed.setContent("修訂後的內容");
        articleRepository.saveAndFlush(managed);
        em.clear();

        Article after = articleRepository.findById(created.getId()).orElseThrow();
        assertThat(after.getContent()).isEqualTo("修訂後的內容");
        assertThat(after.getUpdatedAt()).isAfter(createdUpdatedAt);
        assertThat(after.getCreatedAt()).isEqualTo(createdAt);
    }

    @Test
    void unchangedContent_isNotAModification_updatedAtStaysTheSame() {
        Article created = articleRepository.saveAndFlush(newArticle("初版"));
        em.clear();
        LocalDateTime createdUpdatedAt = articleRepository.findById(created.getId()).orElseThrow().getUpdatedAt();
        em.clear();

        Article managed = articleRepository.findById(created.getId()).orElseThrow();
        // 寫入與現有資料完全相同的值，Hibernate 不視為異動，不觸發 LastModifiedDate
        managed.setTitle("初版");
        managed.setContent("內容");
        managed.setCategory(null);
        articleRepository.saveAndFlush(managed);
        em.clear();

        assertThat(articleRepository.findById(created.getId()).orElseThrow().getUpdatedAt())
                .isEqualTo(createdUpdatedAt);
    }

    private static Article newArticle(String title) {
        Article article = new Article();
        article.setTitle(title);
        article.setContent("內容");
        article.setCategory(null);
        return article;
    }

    private static void assertCloseToTaipeiNow(LocalDateTime actual) {
        assertThat(actual).isCloseTo(LocalDateTime.now(TAIPEI), within(1, ChronoUnit.MINUTES));
    }
}
