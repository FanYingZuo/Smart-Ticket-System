package com.smartticket.aiassist.triage;

import com.smartticket.aiassist.config.OpenApiConfig;
import com.smartticket.aiassist.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工單分類，供 ticket-service 建單時呼叫（architecture.md 5.1、9.4）。
 * {@code /internal/**} 只接受 {@code SERVICE} 角色，由 SecurityConfig 在解析請求內容之前檢查。
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "內部（服務間）", description = "只限服務帳號呼叫（SERVICE 角色，architecture.md 4.1）；一般使用者與業務角色不可呼叫。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class InternalTriageController {

    private final TicketTriageService service;

    /** 欄位限制同建單（architecture.md 9.1）。 */
    public record TriageRequest(
            @NotBlank(message = "必填")
            @Size(max = 255, message = "長度不可超過 255 個字元")
            String title,

            @Size(max = 5000, message = "長度不可超過 5000 個字元")
            String description) {
    }

    @PostMapping("/internal/triage")
    @Operation(
            summary = "工單分類（只限服務帳號）",
            description = "供 ticket-service 建單時呼叫，回傳 category、priority、suggestedTeam、estimatedHours。"
                    + "只接受帶 SERVICE 角色的 Token（ticket-service 以 Client Credentials 取得）；使用者 Token 回 403。"
                    + "分類失敗時 ticket-service 採用建單請求中的 priority 與 category。")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "title 必填，≤255 字；description 選填，≤5000 字。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "分類範例", value = """
                            {
                              "title": "VPN 無法連線",
                              "description": "在家使用 VPN 連線時顯示逾時"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "分類成功"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：title 空白或超過長度"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：Token 沒有 SERVICE 角色"),
            @ApiResponse(responseCode = "503", description = "AI_UNAVAILABLE：模型呼叫失敗或逾時")
    })
    public TicketTriage triage(@Valid @RequestBody TriageRequest request) {
        TriageResult result = service.triage(request.title(), request.description());
        if (!result.isSuccess()) {
            String message = "AI 分類暫時無法使用";
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE", message,
                    message + "（失敗類型 " + result.failure()
                            + (result.detail() == null ? "" : ", " + result.detail()) + "）");
        }
        return result.triage();
    }
}
