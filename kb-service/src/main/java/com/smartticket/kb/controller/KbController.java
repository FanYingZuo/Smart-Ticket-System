package com.smartticket.kb.controller;

import com.smartticket.kb.config.OpenApiConfig;
import com.smartticket.kb.dto.KbSearchRequest;
import com.smartticket.kb.dto.KbSearchResponse;
import com.smartticket.kb.rag.KbIndexService;
import com.smartticket.kb.rag.KbSearchService;
import com.smartticket.kb.rag.ReindexResult;
import com.smartticket.kb.security.JwtArticleCaller;
import com.smartticket.kb.service.ArticleAction;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "知識庫搜尋", description = "向量檢索與補索引（architecture.md 5.1、9.2）。需要 Bearer Token。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class KbController {

    private final KbSearchService searchService;
    private final KbIndexService indexService;

    @PostMapping("/search")
    @RequiresArticlePermission(ArticleAction.READ)
    @Operation(
            summary = "知識庫搜尋",
            description = """
                    向量檢索，依角色做 Metadata Filtering：EMPLOYEE 只搜文章；ENGINEER、ADMIN 搜文章與已結案工單。\
                    結果依 score 由高到低排列。須帶一個業務角色（architecture.md 4.1、5.1）。""")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "query 必填，去頭尾空白後 1–1000 字；topK 選填，預設 4，範圍 1–10。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "搜尋範例", value = """
                            {
                              "query": "VPN 連線逾時怎麼辦",
                              "topK": 4
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "搜尋成功，回應為 {results: [...]}"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：query 空白或超過長度、topK 超出 1–10"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：沒有業務角色，或 Token 帶兩個以上業務角色"),
            @ApiResponse(responseCode = "503", description = "KB_SEARCH_UNAVAILABLE：embedding 或 Chroma 不可用")
    })
    public KbSearchResponse search(
            @RequestBody KbSearchRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return new KbSearchResponse(searchService.search(request.query(), request.topK(),
                JwtArticleCaller.from(jwt)));
    }

    @PostMapping("/reindex")
    @RequiresArticlePermission(ArticleAction.REINDEX)
    @Operation(
            summary = "重建全部文章的向量索引",
            description = "逐篇重新索引全部文章，回傳成功與失敗的筆數。只限 ADMIN（architecture.md 5.1）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "補索引完成，回應為 {indexedArticles, failedArticles}"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色")
    })
    public ReindexResult reindex(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return indexService.reindex(JwtArticleCaller.from(jwt));
    }
}
