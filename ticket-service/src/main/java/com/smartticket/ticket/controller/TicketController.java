package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.TicketResponse;
import com.smartticket.ticket.dto.TransitionRequest;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.service.TicketTransitionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tickets")
@RequiredArgsConstructor
public class TicketController {

    /** Keycloak 整合前無法辨識呼叫者的過渡值（architecture.md 9.3）。 */
    private static final String UNAUTHENTICATED_ACTOR = "UNAUTHENTICATED";

    private final TicketTransitionService transitionService;

    // 路徑變數名稱明寫，不依賴編譯器的 -parameters 設定
    @PutMapping("/{id}/transition")
    public TicketResponse transition(
            @PathVariable("id") Long id, @Valid @RequestBody TransitionRequest request) {
        return TicketResponse.from(transitionService.transition(
                id,
                TicketStatus.valueOf(request.toStatus()),
                request.reason(),
                UNAUTHENTICATED_ACTOR));
    }
}
