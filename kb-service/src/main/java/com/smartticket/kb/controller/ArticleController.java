package com.smartticket.kb.controller;

import com.smartticket.kb.dto.ArticleRequest;
import com.smartticket.kb.dto.ArticleResponse;
import com.smartticket.kb.dto.PageResponse;
import com.smartticket.kb.security.JwtArticleCaller;
import com.smartticket.kb.service.ArticleAction;
import com.smartticket.kb.service.ArticleService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 知識庫文章 API（architecture.md 9.2）。
 * 本類別的端點在解析請求內容之前先由 {@link ArticleAccessInterceptor} 檢查權限，新增端點須標示
 * {@link RequiresArticlePermission}，否則一律 403。
 */
@RestController
@RequestMapping("/api/articles")
@RequiredArgsConstructor
public class ArticleController {

    private final ArticleService articleService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresArticlePermission(ArticleAction.WRITE)
    public ArticleResponse create(
            @Valid @RequestBody ArticleRequest request, @AuthenticationPrincipal Jwt jwt) {
        return ArticleResponse.from(articleService.create(
                request.title(), request.content(), request.category(), JwtArticleCaller.from(jwt)));
    }

    @GetMapping
    @RequiresArticlePermission(ArticleAction.READ)
    public PageResponse<ArticleResponse> search(
            @RequestParam MultiValueMap<String, String> parameters, @AuthenticationPrincipal Jwt jwt) {
        ArticleSearchParameters search = ArticleSearchParameters.parse(parameters);
        return PageResponse.from(
                articleService.search(search.category(), search.pageable(), JwtArticleCaller.from(jwt)),
                ArticleResponse::from);
    }

    @GetMapping("/{id}")
    @RequiresArticlePermission(ArticleAction.READ)
    public ArticleResponse get(@PathVariable("id") Long id, @AuthenticationPrincipal Jwt jwt) {
        return ArticleResponse.from(articleService.get(id, JwtArticleCaller.from(jwt)));
    }

    @PutMapping("/{id}")
    @RequiresArticlePermission(ArticleAction.WRITE)
    public ArticleResponse update(@PathVariable("id") Long id,
            @Valid @RequestBody ArticleRequest request, @AuthenticationPrincipal Jwt jwt) {
        return ArticleResponse.from(articleService.update(
                id, request.title(), request.content(), request.category(), JwtArticleCaller.from(jwt)));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresArticlePermission(ArticleAction.DELETE)
    public void delete(@PathVariable("id") Long id, @AuthenticationPrincipal Jwt jwt) {
        articleService.delete(id, JwtArticleCaller.from(jwt));
    }
}
