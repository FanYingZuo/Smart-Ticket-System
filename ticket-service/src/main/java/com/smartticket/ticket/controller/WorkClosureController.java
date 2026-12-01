package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.LocalDateTimeText;
import com.smartticket.ticket.dto.PageResponse;
import com.smartticket.ticket.dto.WorkClosureRequest;
import com.smartticket.ticket.dto.WorkClosureResponse;
import com.smartticket.ticket.security.JwtTicketCaller;
import com.smartticket.ticket.service.WorkClosureService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 臨時停班管理 API（architecture.md 9.1），限管理者。
 * 本類別的所有端點在解析請求內容之前先由 {@link WorkClosureAccessInterceptor} 檢查權限。
 */
@RestController
@RequestMapping("/api/work-closures")
@RequiredArgsConstructor
public class WorkClosureController {

    private final WorkClosureService workClosureService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WorkClosureResponse register(
            @Valid @RequestBody WorkClosureRequest request, @AuthenticationPrincipal Jwt jwt) {
        return WorkClosureResponse.from(workClosureService.register(
                // 格式已由 @IsoLocalDateTime 驗證
                LocalDateTimeText.parse(request.startsAt()).orElseThrow(),
                LocalDateTimeText.parse(request.endsAt()).orElseThrow(),
                request.reason(),
                JwtTicketCaller.from(jwt)));
    }

    @GetMapping
    public PageResponse<WorkClosureResponse> search(
            @RequestParam MultiValueMap<String, String> parameters, @AuthenticationPrincipal Jwt jwt) {
        WorkClosureSearchParameters search = WorkClosureSearchParameters.parse(parameters);
        return PageResponse.from(
                workClosureService.search(search.from(), search.to(), search.includeCancelled(),
                        search.pageable(), JwtTicketCaller.from(jwt)),
                WorkClosureResponse::from);
    }

    @PostMapping("/{id}/cancel")
    public WorkClosureResponse cancel(@PathVariable("id") Long id, @AuthenticationPrincipal Jwt jwt) {
        return WorkClosureResponse.from(workClosureService.cancel(id, JwtTicketCaller.from(jwt)));
    }
}
