package com.smartticket.ticket.controller;

import com.smartticket.ticket.config.OpenApiConfig;
import com.smartticket.ticket.dto.LocalDateTimeText;
import com.smartticket.ticket.dto.PageResponse;
import com.smartticket.ticket.dto.WorkClosureRequest;
import com.smartticket.ticket.dto.WorkClosureResponse;
import com.smartticket.ticket.security.JwtTicketCaller;
import com.smartticket.ticket.service.WorkClosureService;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 臨時停班管理 API（architecture.md 9.1），限管理者。
 * 本類別的所有端點在解析請求內容之前先由 {@link WorkClosureAccessInterceptor} 檢查權限。
 */
@RestController
@RequestMapping("/api/work-closures")
@RequiredArgsConstructor
@Tag(name = "臨時停班", description = "臨時停班登記、查詢與取消，只限 ADMIN（architecture.md 9.1）。需要 Bearer Token。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class WorkClosureController {

    private final WorkClosureService workClosureService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "登記臨時停班",
            description = "登記全天或部分時段的停班（時間為 Asia/Taipei 當地時間），登記後立即生效，不需重啟。"
                    + "只限 ADMIN；操作者取自 Token 的 preferred_username。")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "startsAt、endsAt 為 ISO-8601 當地時間（不含時區）；endsAt 須晚於 startsAt。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "登記範例", value = """
                            {
                              "startsAt": "2026-12-09T13:00",
                              "endsAt": "2026-12-09T18:00",
                              "reason": "颱風假，下午提前停班"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "登記成功"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：時間格式錯誤、reason 為空白，或 endsAt 不晚於 startsAt"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色")
    })
    public WorkClosureResponse register(
            @Valid @RequestBody WorkClosureRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return WorkClosureResponse.from(workClosureService.register(
                // 格式已由 @IsoLocalDateTime 驗證
                LocalDateTimeText.parse(request.startsAt()).orElseThrow(),
                LocalDateTimeText.parse(request.endsAt()).orElseThrow(),
                request.reason(),
                JwtTicketCaller.from(jwt)));
    }

    @GetMapping
    @Operation(
            summary = "查詢臨時停班清單",
            description = "可依期間篩選；預設不含已取消的紀錄。只限 ADMIN。")
    @Parameters({
            @Parameter(in = ParameterIn.QUERY, name = "from",
                    description = "期間起點（含），ISO-8601 當地時間", example = "2026-12-01T00:00"),
            @Parameter(in = ParameterIn.QUERY, name = "to",
                    description = "期間終點，ISO-8601 當地時間", example = "2026-12-31T23:59"),
            @Parameter(in = ParameterIn.QUERY, name = "includeCancelled",
                    description = "是否包含已取消的紀錄，預設 false", example = "false"),
            @Parameter(in = ParameterIn.QUERY, name = "page", description = "頁次，從 0 起算", example = "0"),
            @Parameter(in = ParameterIn.QUERY, name = "size", description = "每頁筆數，預設 20、最多 100",
                    example = "20"),
            @Parameter(in = ParameterIn.QUERY, name = "sort",
                    description = "欄位[,asc|desc]，可用欄位：id、startsAt、endsAt、createdAt、cancelledAt",
                    example = "startsAt,desc")
    })
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功，回應為分頁結構"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：參數值不合法"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色")
    })
    public PageResponse<WorkClosureResponse> search(
            @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        WorkClosureSearchParameters search = WorkClosureSearchParameters.parse(parameters);
        return PageResponse.from(
                workClosureService.search(search.from(), search.to(), search.includeCancelled(),
                        search.pageable(), JwtTicketCaller.from(jwt)),
                WorkClosureResponse::from);
    }

    @PostMapping("/{id}/cancel")
    @Operation(
            summary = "取消臨時停班",
            description = "取消誤登的停班。寫入取消者與取消時間，不刪除紀錄。只限 ADMIN。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "取消成功"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色"),
            @ApiResponse(responseCode = "404", description = "WORK_CLOSURE_NOT_FOUND：找不到臨時停班紀錄"),
            @ApiResponse(responseCode = "409", description = "WORK_CLOSURE_ALREADY_CANCELLED：已取消，不可再取消")
    })
    public WorkClosureResponse cancel(
            @Parameter(description = "臨時停班 ID", example = "1") @PathVariable("id") Long id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return WorkClosureResponse.from(workClosureService.cancel(id, JwtTicketCaller.from(jwt)));
    }
}
