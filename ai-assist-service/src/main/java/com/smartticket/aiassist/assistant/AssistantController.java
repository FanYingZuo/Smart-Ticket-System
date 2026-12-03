package com.smartticket.aiassist.assistant;

import com.smartticket.aiassist.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Collection;
import java.util.Map;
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

    public record ChatRequest(
            @NotBlank(message = "必填")
            @Size(max = 2000, message = "長度不可超過 2000 個字元")
            String message) {
    }

    @PostMapping("/chat")
    public ChatReply chat(@Valid @RequestBody ChatRequest request, @AuthenticationPrincipal Jwt jwt) {
        requireAtMostOneBusinessRole(jwt);
        return service.chat(request.message(), jwt.getTokenValue());
    }

    /** 帶兩個以上業務角色一律 403（architecture.md 4.1）；在呼叫模型與其他服務之前檢查。 */
    private static void requireAtMostOneBusinessRole(Jwt jwt) {
        if (jwt.getClaims().get("realm_access") instanceof Map<?, ?> access
                && access.get("roles") instanceof Collection<?> roles
                && BUSINESS_ROLES.stream().filter(role -> roles.contains(role)).count() > 1) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "帳號角色設定錯誤，請聯絡系統管理員");
        }
    }
}
