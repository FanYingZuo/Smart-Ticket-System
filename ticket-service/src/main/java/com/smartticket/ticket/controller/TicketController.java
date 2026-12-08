package com.smartticket.ticket.controller;

import com.smartticket.ticket.config.OpenApiConfig;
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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "工單", description = "工單建立、查詢、狀態轉移與轉派（architecture.md 9.1）。需要 Bearer Token。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class TicketController {

    private final TicketTransitionService transitionService;
    private final TicketCreationService creationService;
    private final TicketReassignmentService reassignmentService;
    private final TicketQueryService queryService;

    /** 查詢參數全部以字串接收，框架不做轉型；權限檢查因此能排在解析參數值之前（architecture.md 9.1）。 */
    @GetMapping
    @Operation(
            summary = "查詢工單清單",
            description = """
                    分頁、排序與篩選。EMPLOYEE 只會看到自己開的工單。`needsEscalation`、`securityIncident`、\
                    `difficultyScore`、`urgencyScore`、`impactScore` 的篩選與排序只限 ENGINEER、ADMIN；\
                    EMPLOYEE 使用這些參數時回 403。未帶 sort 時為 createdAt,desc，並以 id desc 作第二排序。""")
    @Parameters({
            @Parameter(in = ParameterIn.QUERY, name = "status",
                    description = "狀態篩選：OPEN、ASSIGNED、PENDING、RESOLVED、CLOSED", example = "ASSIGNED"),
            @Parameter(in = ParameterIn.QUERY, name = "priority",
                    description = "優先級篩選：P1、P2、P3", example = "P1"),
            @Parameter(in = ParameterIn.QUERY, name = "assignedTeam", description = "負責組別", example = "網路組"),
            @Parameter(in = ParameterIn.QUERY, name = "assigneeId", description = "負責工程師 ID（正整數）",
                    example = "7"),
            @Parameter(in = ParameterIn.QUERY, name = "needsEscalation",
                    description = "限 ENGINEER、ADMIN：true 只篩出已判定需主管介入的工單", example = "true"),
            @Parameter(in = ParameterIn.QUERY, name = "securityIncident",
                    description = "限 ENGINEER、ADMIN：true 只篩出資安事件；false 不含 NULL", example = "false"),
            @Parameter(in = ParameterIn.QUERY, name = "page", description = "頁次，從 0 起算", example = "0"),
            @Parameter(in = ParameterIn.QUERY, name = "size", description = "每頁筆數，預設 20、最多 100",
                    example = "20"),
            @Parameter(in = ParameterIn.QUERY, name = "sort",
                    description = "欄位[,asc|desc]。所有角色：createdAt、updatedAt、priority；"
                            + "限 ENGINEER、ADMIN：difficultyScore、urgencyScore、impactScore。NULL 一律排最後。",
                    example = "createdAt,desc")
    })
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功，回應為分頁結構 {content, page, size, totalElements, totalPages}"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：參數值不合法（同一參數重複出現也是）"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：多個業務角色、EMPLOYEE 使用限定的篩選或排序")
    })
    public PageResponse<TicketDetailResponse> search(
            @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        TicketCaller caller = JwtTicketCaller.from(jwt);
        queryService.requireSearchPermission(
                parameters.keySet(), TicketSearchParameters.sortFields(parameters), caller);
        TicketSearchCriteria criteria = TicketSearchParameters.parse(parameters);
        boolean includeJevResult = queryService.canViewJevResult(caller);
        return PageResponse.from(queryService.search(criteria, caller),
                ticket -> TicketDetailResponse.from(ticket, includeJevResult));
    }

    @GetMapping("/{id}")
    @Operation(
            summary = "查詢單一工單詳情",
            description = "回傳工單完整欄位與 SLA 欄位。Jev 標記與分數只對 ENGINEER、ADMIN 出現。"
                    + "EMPLOYEE 只能查自己開的工單。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：不是開單人（EMPLOYEE）或多個業務角色"),
            @ApiResponse(responseCode = "404", description = "TICKET_NOT_FOUND：找不到工單")
    })
    public TicketDetailResponse get(
            @Parameter(description = "工單 ID", example = "1") @PathVariable("id") Long id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        TicketCaller caller = JwtTicketCaller.from(jwt);
        return TicketDetailResponse.from(queryService.get(id, caller), queryService.canViewJevResult(caller));
    }

    @GetMapping("/{id}/transitions")
    @Operation(
            summary = "查詢工單狀態轉移歷程",
            description = "依 changedAt 由舊到新、同時間再依 id 排序，不分頁。權限同查詢工單詳情。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：無權查看此工單"),
            @ApiResponse(responseCode = "404", description = "TICKET_NOT_FOUND：找不到工單")
    })
    public List<StatusTransitionResponse> transitions(
            @Parameter(description = "工單 ID", example = "1") @PathVariable("id") Long id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return queryService.transitions(id, JwtTicketCaller.from(jwt)).stream()
                .map(StatusTransitionResponse::from)
                .toList();
    }

    @GetMapping("/{id}/pauses")
    @Operation(
            summary = "查詢工單停表歷程",
            description = "依 enteredAt 由舊到新，不分頁。exitedAt 仍在 PENDING 時為 null。權限同查詢工單詳情。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查詢成功"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：無權查看此工單"),
            @ApiResponse(responseCode = "404", description = "TICKET_NOT_FOUND：找不到工單")
    })
    public List<PauseHistoryResponse> pauses(
            @Parameter(description = "工單 ID", example = "1") @PathVariable("id") Long id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return queryService.pauses(id, JwtTicketCaller.from(jwt)).stream()
                .map(PauseHistoryResponse::from)
                .toList();
    }

    // 方法名稱與 TicketCreateAccessInterceptor.CREATE_METHOD_NAME 對應；權限在解析 body 前就已檢查
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "建立工單",
            description = """
                    建立工單，開單人取自 Token 的 sub，請求內容不接受指定。建單交易之外會呼叫 AI 分類；\
                    分類失敗或逾時時採用請求中的 priority 與 category（architecture.md 5.1、9.1）。\
                    所有業務角色都可建單；沒有業務角色的 Token 也可建單。""")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "建單內容。priority 必填，作為 AI 分類失敗時的備援。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "建單範例", value = """
                            {
                              "title": "VPN 無法連線",
                              "description": "在家使用 VPN 連線時顯示逾時",
                              "priority": "P2",
                              "category": "網路"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "建立成功，回應為工單摘要"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：title 必填、priority 必須為 P1～P3 等"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：Token 帶兩個以上業務角色")
    })
    public TicketResponse create(@Valid @RequestBody CreateTicketRequest request,
                                 @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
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
    @Operation(
            summary = "工單狀態轉移",
            description = """
                    依 4.1 的角色與權限對照執行轉移。非法轉移（如 CLOSED → ASSIGNED、OPEN → RESOLVED）回 409。\
                    OPEN → ASSIGNED 是系統動作，經 API 執行一律回 403。每次轉移寫入歷程。""")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "toStatus 必填；reason 選填，≤255 字。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "轉移範例", value = """
                            {
                              "toStatus": "RESOLVED",
                              "reason": "已重新設定 VPN 憑證"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "轉移成功，回應為工單摘要"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：toStatus 不是合法的狀態"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：無權執行此轉移；或 OPEN → ASSIGNED 經 API 執行"),
            @ApiResponse(responseCode = "404", description = "TICKET_NOT_FOUND：找不到工單"),
            @ApiResponse(responseCode = "409", description = "INVALID_STATUS_TRANSITION：不允許的狀態轉移；"
                    + "REOPEN_WINDOW_EXPIRED：超過重開期限；CONCURRENT_MODIFICATION：併發衝突，請重新讀取後再試")
    })
    public TicketResponse transition(
            @Parameter(description = "工單 ID", example = "1") @PathVariable("id") Long id,
            @Valid @RequestBody TransitionRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return TicketResponse.from(transitionService.transitionByUser(
                id,
                TicketStatus.valueOf(request.toStatus()),
                request.reason(),
                // 呼叫者身分與操作者名稱都取自 Token（architecture.md 4.1、9.3）；權限由 Service 判斷
                JwtTicketCaller.from(jwt)));
    }

    @PutMapping("/{id}/assign")
    @Operation(
            summary = "轉派工單到另一組",
            description = """
                    只限 ASSIGNED、PENDING 狀態，且須轉到不同的組別；工程師由系統挑選。\
                    寫入一筆 from 與 to 相同的歷程並發布 ticket.reassigned。權限依 4.1：ADMIN 可轉派，ENGINEER 只限自己負責的工單。""")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "team 必填，須為已設定的組別；reason 選填。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "轉派範例", value = """
                            {
                              "team": "網路組",
                              "reason": "屬於網路設備問題"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "轉派成功，回應為工單摘要"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：team 必填或不是已設定的組別"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：權限不足（EMPLOYEE，或非負責工程師的 ENGINEER）"),
            @ApiResponse(responseCode = "404", description = "TICKET_NOT_FOUND：找不到工單"),
            @ApiResponse(responseCode = "409", description = "REASSIGNMENT_NOT_ALLOWED：狀態不是 ASSIGNED、PENDING，或目標與目前組別相同；"
                    + "NO_ASSIGNEE_AVAILABLE：目標組別沒有工程師")
    })
    public TicketResponse assign(
            @Parameter(description = "工單 ID", example = "1") @PathVariable("id") Long id,
            @Valid @RequestBody AssignRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return TicketResponse.from(reassignmentService.reassign(
                id, request.team(), request.reason(), JwtTicketCaller.from(jwt)));
    }
}
