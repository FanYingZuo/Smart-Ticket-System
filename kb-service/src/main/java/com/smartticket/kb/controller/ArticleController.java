package com.smartticket.kb.controller;

import com.smartticket.kb.config.OpenApiConfig;
import com.smartticket.kb.dto.ArticleRequest;
import com.smartticket.kb.dto.ArticleResponse;
import com.smartticket.kb.dto.PageResponse;
import com.smartticket.kb.security.JwtArticleCaller;
import com.smartticket.kb.service.ArticleAction;
import com.smartticket.kb.service.ArticleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "知識庫文章", description = "知識庫文章的新增、查詢、更新與刪除（architecture.md 9.2）。需要 Bearer Token。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class ArticleController {

    private final ArticleService articleService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresArticlePermission(ArticleAction.WRITE)
    @Operation(
            summary = "新增知識庫文章",
            description = "新增文章，交易提交後同步更新向量索引。須帶 ENGINEER 或 ADMIN 角色（architecture.md 4.1、5.1）。")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "title、content 必填；category 選填。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "新增範例", value = """
                            {
                              "title": "VPN 連線逾時排除",
                              "content": "1. 確認網路連線正常。2. 重新啟動 VPN 用戶端。3. 若仍失敗，請開單給網路組。",
                              "category": "網路"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "新增成功"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：title 或 content 為空白、超過長度上限"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：權限不足，或沒有業務角色，或 Token 帶兩個以上業務角色")
    })
    public ArticleResponse create(
            @Valid @RequestBody ArticleRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return ArticleResponse.from(articleService.create(
                request.title(), request.content(), request.category(), JwtArticleCaller.from(jwt)));
    }

    @GetMapping
    @RequiresArticlePermission(ArticleAction.READ)
    @Operation(
            summary = "查詢文章清單",
            description = "分頁查詢，可依 category 篩選。須帶一個業務角色（architecture.md 4.1）。")
    @Parameters({
            @Parameter(in = ParameterIn.QUERY, name = "category", description = "分類篩選", example = "網路"),
            @Parameter(in = ParameterIn.QUERY, name = "page", description = "頁次，從 0 起算", example = "0"),
            @Parameter(in = ParameterIn.QUERY, name = "size", description = "每頁筆數，預設 20、最多 100",
                    example = "20")
    })
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功，回應為分頁結構 {content, page, size, totalElements, totalPages}"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：分頁參數不合法"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：沒有業務角色，或 Token 帶兩個以上業務角色")
    })
    public PageResponse<ArticleResponse> search(
            @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        ArticleSearchParameters search = ArticleSearchParameters.parse(parameters);
        return PageResponse.from(
                articleService.search(search.category(), search.pageable(), JwtArticleCaller.from(jwt)),
                ArticleResponse::from);
    }

    @GetMapping("/{id}")
    @RequiresArticlePermission(ArticleAction.READ)
    @Operation(summary = "查詢單一文章", description = "依 ID 查詢文章內容。須帶一個業務角色。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：沒有業務角色，或 Token 帶兩個以上業務角色"),
            @ApiResponse(responseCode = "404", description = "ARTICLE_NOT_FOUND：找不到文章")
    })
    public ArticleResponse get(
            @Parameter(description = "文章 ID", example = "1") @PathVariable("id") Long id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return ArticleResponse.from(articleService.get(id, JwtArticleCaller.from(jwt)));
    }

    @PutMapping("/{id}")
    @RequiresArticlePermission(ArticleAction.WRITE)
    @Operation(
            summary = "更新文章",
            description = "整筆取代文章內容（title、content、category），交易提交後同步更新向量索引。須帶 ENGINEER 或 ADMIN 角色。")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "與新增相同：title、content 必填；category 選填。整筆取代。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "更新範例", value = """
                            {
                              "title": "VPN 連線逾時排除（2026 版）",
                              "content": "1. 確認網路連線正常。2. 更新 VPN 用戶端至最新版本。",
                              "category": "網路"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "更新成功"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：title 或 content 不合法"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：權限不足，或沒有業務角色，或 Token 帶兩個以上業務角色"),
            @ApiResponse(responseCode = "404", description = "ARTICLE_NOT_FOUND：找不到文章")
    })
    public ArticleResponse update(
            @Parameter(description = "文章 ID", example = "1") @PathVariable("id") Long id,
            @Valid @RequestBody ArticleRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return ArticleResponse.from(articleService.update(
                id, request.title(), request.content(), request.category(), JwtArticleCaller.from(jwt)));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresArticlePermission(ArticleAction.DELETE)
    @Operation(summary = "刪除文章", description = "刪除文章，交易提交後同步移除其向量索引。只限 ADMIN。成功回 204，無回應內容。")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "刪除成功"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色"),
            @ApiResponse(responseCode = "404", description = "ARTICLE_NOT_FOUND：找不到文章")
    })
    public void delete(
            @Parameter(description = "文章 ID", example = "1") @PathVariable("id") Long id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        articleService.delete(id, JwtArticleCaller.from(jwt));
    }
}
