package com.smartticket.aiassist.triage;

import com.smartticket.aiassist.web.ApiException;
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
