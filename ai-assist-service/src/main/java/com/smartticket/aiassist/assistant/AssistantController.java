package com.smartticket.aiassist.assistant;

import com.smartticket.aiassist.security.RealmRoles;
import com.smartticket.aiassist.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {

    private static final Set<String> BUSINESS_ROLES = Set.of("EMPLOYEE", "ENGINEER", "ADMIN");

    private final AssistantService service;
    private final AskService askService;

    public record ChatRequest(
            @NotBlank(message = "必填")
            @Size(max = 2000, message = "長度不可超過 2000 個字元")
            String message) {
    }

    /**
     * RAG 問答請求（architecture.md 5.1）。question 去頭尾空白後驗證長度；useRag 預設 true，false 只限 ADMIN。
     */
    public record AskRequest(
            @NotBlank(message = "必填")
            @Size(max = 1000, message = "長度不可超過 1000 個字元")
            String question,

            Boolean useRag) {

        public AskRequest {
            if (question != null) {
                question = question.strip();
            }
        }
    }

    @PostMapping("/ask")
    public AskReply ask(@Valid @RequestBody AskRequest request, @AuthenticationPrincipal Jwt jwt) {
        Set<String> roles = requireOneBusinessRole(jwt);
        boolean useRag = request.useRag() == null || request.useRag();
        if (!useRag && !roles.contains("ADMIN")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "只有 ADMIN 可以關閉知識庫檢索");
        }
        return askService.ask(request.question(), useRag, jwt.getTokenValue());
    }

    @PostMapping("/chat")
    public ChatReply chat(@Valid @RequestBody ChatRequest request, @AuthenticationPrincipal Jwt jwt) {
        requireOneBusinessRole(jwt);
        return service.chat(request.message(), jwt.getTokenValue());
    }

    /** 須帶一個業務角色：沒有或兩個以上都回 403（architecture.md 4.1）；在呼叫模型與其他服務之前檢查。 */
    private static Set<String> requireOneBusinessRole(Jwt jwt) {
        Set<String> roles = RealmRoles.of(jwt);
        long count = roles.stream().filter(BUSINESS_ROLES::contains).count();
        if (count > 1) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "帳號角色設定錯誤，請聯絡系統管理員");
        }
        if (count == 0) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "沒有權限執行此操作");
        }
        return roles;
    }
}
