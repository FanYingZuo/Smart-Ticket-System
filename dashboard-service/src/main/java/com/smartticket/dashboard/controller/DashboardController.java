package com.smartticket.dashboard.controller;

import com.smartticket.dashboard.config.OpenApiConfig;
import com.smartticket.dashboard.dto.EngineerLoadResponse;
import com.smartticket.dashboard.dto.SlaReportResponse;
import com.smartticket.dashboard.security.DashboardCaller;
import com.smartticket.dashboard.service.DashboardQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工單統計 API（architecture.md 9.5），限管理者。
 * 本類別的所有端點在解析查詢參數之前先由 {@link DashboardAccessInterceptor} 檢查權限。
 */
@RestController
@RequestMapping("/api/dashboard")
@Tag(name = "工單統計", description = "SLA 達成率與工程師負載，只限 ADMIN（architecture.md 9.5）。需要 Bearer Token。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class DashboardController {

    private final DashboardQueryService queryService;

    public DashboardController(DashboardQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/sla")
    @Operation(
            summary = "SLA 達成率",
            description = "依優先級（P1、P2、P3）與整體統計回應與解決的達成率。期間依工單建立時間 created_at 篩選"
                    + "（from 含、to 不含，未帶表示不限）。回應分母為已回應的工單，解決分母為已解決的工單；"
                    + "重開的工單不計入解決。比率為 0～1，四捨五入到小數 4 位，分母為 0 時為 null。"
                    + "資料來源為讀取模型，統計為最終一致。只限 ADMIN。")
    @Parameters({
            @Parameter(in = ParameterIn.QUERY, name = "from",
                    description = "統計起點（含），ISO-8601 Asia/Taipei 當地時間，未帶表示不限",
                    example = "2026-12-01T00:00"),
            @Parameter(in = ParameterIn.QUERY, name = "to",
                    description = "統計終點（不含），ISO-8601 Asia/Taipei 當地時間，未帶表示不限；須晚於 from",
                    example = "2026-12-31T00:00")
    })
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功。範例：priorities 依 P1、P2、P3 排列，"
                    + "responseRate 為 0.9167、resolutionRate 為 null（沒有已解決工單）"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：時間格式錯誤，或 from 不早於 to"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色")
    })
    public SlaReportResponse sla(
            @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        SlaQueryParameters query = SlaQueryParameters.parse(parameters);
        return queryService.sla(query.from(), query.to(), DashboardCaller.from(jwt));
    }

    @GetMapping("/engineer-load")
    @Operation(
            summary = "工程師負載",
            description = "各工程師未結案（ASSIGNED、PENDING）的工單數，依 total 由多到少排序，同數量時依 assigneeId 由小到大。"
                    + "沒有未結案工單的工程師不列出。資料來源為讀取模型，統計為最終一致。只限 ADMIN。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功，engineers 可能為空陣列"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：非 ADMIN，或 Token 帶兩個以上業務角色")
    })
    public EngineerLoadResponse engineerLoad(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return queryService.engineerLoad(DashboardCaller.from(jwt));
    }
}
