package com.smartticket.kb.service;

import com.smartticket.kb.entity.Article;
import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.repository.ArticleRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 文章異動會發布索引事件，權限不足時不發布（architecture.md 5.1「同步時機」）。 */
class ArticleServiceEventTest {

    private final ArticleRepository repository = mock(ArticleRepository.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final ArticleService service = new ArticleService(repository, publisher);
    private final ArticleCaller engineer = new ArticleCaller(Set.of("ENGINEER"));

    @Test
    void createPublishesCreateEventWithSavedSnapshot() {
        when(repository.save(any(Article.class))).thenAnswer(invocation -> {
            Article article = invocation.getArgument(0);
            article.setId(12L);
            return article;
        });

        service.create("VPN", "內容", "  ", engineer);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        ArticleIndexEvent event = (ArticleIndexEvent) captor.getValue();
        assertThat(event.operation()).isEqualTo(ArticleIndexEvent.Operation.CREATE);
        assertThat(event.articleId()).isEqualTo(12L);
        assertThat(event.title()).isEqualTo("VPN");
        assertThat(event.category()).isNull();
    }

    @Test
    void updatePublishesUpdateEvent() {
        Article existing = new Article();
        existing.setId(12L);
        existing.setTitle("舊");
        existing.setContent("舊內容");
        when(repository.findById(12L)).thenReturn(Optional.of(existing));
        when(repository.saveAndFlush(any(Article.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.update(12L, "新", "新內容", "network", engineer);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        ArticleIndexEvent event = (ArticleIndexEvent) captor.getValue();
        assertThat(event.operation()).isEqualTo(ArticleIndexEvent.Operation.UPDATE);
        assertThat(event.articleId()).isEqualTo(12L);
        assertThat(event.content()).isEqualTo("新內容");
        assertThat(event.category()).isEqualTo("network");
    }

    @Test
    void deletePublishesDeleteEventWithIdOnly() {
        Article existing = new Article();
        existing.setId(12L);
        when(repository.findById(12L)).thenReturn(Optional.of(existing));
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);

        service.delete(12L, new ArticleCaller(Set.of("ADMIN")));

        verify(publisher).publishEvent(captor.capture());
        ArticleIndexEvent event = (ArticleIndexEvent) captor.getValue();
        assertThat(event.operation()).isEqualTo(ArticleIndexEvent.Operation.DELETE);
        assertThat(event.articleId()).isEqualTo(12L);
        assertThat(event.title()).isNull();
    }

    @Test
    void forbiddenWriteDoesNotPublishAnything() {
        ArticleCaller employee = new ArticleCaller(Set.of("EMPLOYEE"));

        assertThatThrownBy(() -> service.create("VPN", "內容", null, employee))
                .isInstanceOf(BusinessException.class);
        verify(publisher, never()).publishEvent(any(Object.class));
    }
}
