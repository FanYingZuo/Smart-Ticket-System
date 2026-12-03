package com.smartticket.kb.dto;

import com.smartticket.kb.entity.Article;

import java.time.LocalDateTime;

/** 文章回應。 */
public record ArticleResponse(
        Long id,
        String title,
        String content,
        String category,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static ArticleResponse from(Article article) {
        return new ArticleResponse(
                article.getId(),
                article.getTitle(),
                article.getContent(),
                article.getCategory(),
                article.getCreatedAt(),
                article.getUpdatedAt());
    }
}
