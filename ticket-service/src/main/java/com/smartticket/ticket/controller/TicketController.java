package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.TicketResponse;
import com.smartticket.ticket.dto.TransitionRequest;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.security.JwtTicketCaller;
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
        return TicketResponse.from(transitionService.transitionByUser(
                id,
                TicketStatus.valueOf(request.toStatus()),
                request.reason(),
                // 呼叫者身分與操作者名稱都取自 Token（architecture.md 4.1、9.3）；權限由 Service 判斷
                JwtTicketCaller.from(jwt)));
    }
}
