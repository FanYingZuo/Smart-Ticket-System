package com.smartticket.kb.controller;

import com.smartticket.kb.dto.KbSearchRequest;
import com.smartticket.kb.dto.KbSearchResponse;
import com.smartticket.kb.rag.KbIndexService;
import com.smartticket.kb.rag.KbSearchService;
import com.smartticket.kb.rag.ReindexResult;
import com.smartticket.kb.security.JwtArticleCaller;
import com.smartticket.kb.service.ArticleAction;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 知識庫搜尋與補索引（architecture.md 9.2）。權限由 {@link ArticleAccessInterceptor} 在解析請求內容之前檢查。
 */
@RestController
@RequestMapping("/api/kb")
@RequiredArgsConstructor
public class KbController {

    private final KbSearchService searchService;
    private final KbIndexService indexService;

    @PostMapping("/search")
    @RequiresArticlePermission(ArticleAction.READ)
    public KbSearchResponse search(@RequestBody KbSearchRequest request, @AuthenticationPrincipal Jwt jwt) {
        return new KbSearchResponse(searchService.search(request.query(), request.topK(),
                JwtArticleCaller.from(jwt)));
    }

    @PostMapping("/reindex")
    @RequiresArticlePermission(ArticleAction.REINDEX)
    public ReindexResult reindex(@AuthenticationPrincipal Jwt jwt) {
        return indexService.reindex(JwtArticleCaller.from(jwt));
    }
}
