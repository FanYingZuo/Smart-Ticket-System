package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.TicketResponse;
import com.smartticket.ticket.dto.TransitionRequest;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.security.SecurityConfig;
import com.smartticket.ticket.service.TicketTransitionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tickets")
@RequiredArgsConstructor
public class TicketController {

    private final TicketTransitionService transitionService;

    // 路徑變數名稱明寫，不依賴編譯器的 -parameters 設定
    @PutMapping("/{id}/transition")
    public TicketResponse transition(
            @PathVariable("id") Long id, @Valid @RequestBody TransitionRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return TicketResponse.from(transitionService.transition(
                id,
                TicketStatus.valueOf(request.toStatus()),
                request.reason(),
                // 操作者取自 Token（architecture.md 9.3）；JwtDecoder 已保證此 claim 為非空白字串
                jwt.getClaimAsString(SecurityConfig.USERNAME_CLAIM)));
    }
}
