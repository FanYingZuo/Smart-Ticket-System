package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.AssignRequest;
import com.smartticket.ticket.dto.CreateTicketRequest;
import com.smartticket.ticket.dto.PageResponse;
import com.smartticket.ticket.dto.PauseHistoryResponse;
import com.smartticket.ticket.dto.StatusTransitionResponse;
import com.smartticket.ticket.dto.TicketDetailResponse;
import com.smartticket.ticket.dto.TicketResponse;
import com.smartticket.ticket.dto.TransitionRequest;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.security.JwtTicketCaller;
import com.smartticket.ticket.service.TicketCaller;
import com.smartticket.ticket.service.TicketCreationService;
import com.smartticket.ticket.service.TicketQueryService;
import com.smartticket.ticket.service.TicketReassignmentService;
import com.smartticket.ticket.service.TicketSearchCriteria;
import com.smartticket.ticket.service.TicketTransitionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/tickets")
@RequiredArgsConstructor
public class TicketController {

    private final TicketTransitionService transitionService;
    private final TicketCreationService creationService;
    private final TicketReassignmentService reassignmentService;
    private final TicketQueryService queryService;

    /** 查詢參數全部以字串接收，框架不做轉型；權限檢查因此能排在解析參數值之前（architecture.md 9.1）。 */
    @GetMapping
    public PageResponse<TicketDetailResponse> search(
            @RequestParam MultiValueMap<String, String> parameters, @AuthenticationPrincipal Jwt jwt) {
        TicketCaller caller = JwtTicketCaller.from(jwt);
        queryService.requireSearchPermission(
                parameters.keySet(), TicketSearchParameters.sortFields(parameters), caller);
        TicketSearchCriteria criteria = TicketSearchParameters.parse(parameters);
        boolean includeJevResult = queryService.canViewJevResult(caller);
        return PageResponse.from(queryService.search(criteria, caller),
                ticket -> TicketDetailResponse.from(ticket, includeJevResult));
    }

    @GetMapping("/{id}")
    public TicketDetailResponse get(@PathVariable("id") Long id, @AuthenticationPrincipal Jwt jwt) {
        TicketCaller caller = JwtTicketCaller.from(jwt);
        return TicketDetailResponse.from(queryService.get(id, caller), queryService.canViewJevResult(caller));
    }

    @GetMapping("/{id}/transitions")
    public List<StatusTransitionResponse> transitions(
            @PathVariable("id") Long id, @AuthenticationPrincipal Jwt jwt) {
        return queryService.transitions(id, JwtTicketCaller.from(jwt)).stream()
                .map(StatusTransitionResponse::from)
                .toList();
    }

    @GetMapping("/{id}/pauses")
    public List<PauseHistoryResponse> pauses(@PathVariable("id") Long id, @AuthenticationPrincipal Jwt jwt) {
        return queryService.pauses(id, JwtTicketCaller.from(jwt)).stream()
                .map(PauseHistoryResponse::from)
                .toList();
    }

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
