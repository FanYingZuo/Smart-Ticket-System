package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.AssignRequest;
import com.smartticket.ticket.dto.CreateTicketRequest;
import com.smartticket.ticket.dto.TicketResponse;
import com.smartticket.ticket.dto.TransitionRequest;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.security.JwtTicketCaller;
import com.smartticket.ticket.service.TicketCreationService;
import com.smartticket.ticket.service.TicketReassignmentService;
import com.smartticket.ticket.service.TicketTransitionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tickets")
@RequiredArgsConstructor
public class TicketController {

    private final TicketTransitionService transitionService;
    private final TicketCreationService creationService;
    private final TicketReassignmentService reassignmentService;

    // 方法名稱與 TicketCreateAccessInterceptor.CREATE_METHOD_NAME 對應；權限在解析 body 前就已檢查
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TicketResponse create(@Valid @RequestBody CreateTicketRequest request, @AuthenticationPrincipal Jwt jwt) {
        return TicketResponse.from(creationService.create(
                request.title(),
                request.description(),
                Priority.valueOf(request.priority()),
                request.category(),
                // 開單人取自 Token 的 sub，不接受請求內容指定
                JwtTicketCaller.from(jwt)));
    }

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

    @PutMapping("/{id}/assign")
    public TicketResponse assign(
            @PathVariable("id") Long id, @Valid @RequestBody AssignRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return TicketResponse.from(reassignmentService.reassign(
                id, request.team(), request.reason(), JwtTicketCaller.from(jwt)));
    }
}
