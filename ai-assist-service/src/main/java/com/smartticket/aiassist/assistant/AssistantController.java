package com.smartticket.aiassist.assistant;

import com.smartticket.aiassist.config.OpenApiConfig;
import com.smartticket.aiassist.security.RealmRoles;
import com.smartticket.aiassist.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "AI 助理", description = "RAG 問答與對話式操作（architecture.md 5.1、9.4）。需要 Bearer Token。")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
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
    @Operation(
            summary = "RAG 問答",
            description = "先以問題向 kb-service 檢索（只搜文章或文章與已結案工單，依角色而定），再交給模型回答；"
                    + "沒有足夠內容時 answered 為 false。是否足以回答由 Jev 判斷全部檢索結果（judgedBy=JEV）："
                    + "可以回答時，交給模型與列為來源的是同一組檢索結果，不再套相關度門檻；不可以回答時回固定的找不到文字。"
                    + "Jev 未設定金鑰、逾時（ai.jev.ask-timeout，預設 5 秒）或失敗時，退回相關度門檻（judgedBy=THRESHOLD），"
                    + "問答照常運作。"
                    + "沒有任何檢索結果時 judgedBy=NO_RESULTS，不呼叫 Jev。"
                    + "useRag=false 只限 ADMIN，用於與有 RAG 的回答做對照（judgedBy=DISABLED，不檢索、不呼叫 Jev）。"
                    + "問題與檢索到的內容會送到 Jev（TypeSafe AI）判斷。須帶一個業務角色；Token 會轉傳給 kb-service 做權限判斷。")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "question 必填，去頭尾空白後 1–1000 字；useRag 選填，預設 true。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "問答範例", value = """
                            {
                              "question": "VPN 連線逾時怎麼辦？",
                              "useRag": true
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "問答完成；answered 為 false 時 answer 為固定文字、sources 為空；"
                    + "judgedBy 為 JEV、THRESHOLD、NO_RESULTS 或 DISABLED"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：question 空白或超過 1000 字"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：沒有或帶了兩個以上業務角色；非 ADMIN 使用 useRag=false"),
            @ApiResponse(responseCode = "503", description = "KB_SERVICE_UNAVAILABLE：呼叫 kb-service 逾時、連不上或回 5xx；"
                    + "AI_UNAVAILABLE：模型呼叫失敗或逾時")
    })
    public AskReply ask(
            @Valid @RequestBody AskRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        Set<String> roles = requireOneBusinessRole(jwt);
        boolean useRag = request.useRag() == null || request.useRag();
        if (!useRag && !roles.contains("ADMIN")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "只有 ADMIN 可以關閉知識庫檢索");
        }
        return askService.ask(request.question(), useRag, jwt.getTokenValue());
    }

    @PostMapping("/chat")
    @Operation(
            summary = "對話式操作",
            description = "以 Function Calling 處理指令，目前只有 assignTicket（轉派到另一組）。模型呼叫 ticket-service 時轉傳使用者 Token，"
                    + "權限由 ticket-service 依 4.1 判斷。結果見 action：成功、失敗代碼（例如 TICKET_SERVICE_UNAVAILABLE 表示結果不明，"
                    + "INVALID_ARGUMENT 表示模型給的參數不合法且未呼叫 ticket-service）。須帶一個業務角色。")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "message 必填，最長 2000 字。",
            content = @Content(
                    mediaType = "application/json",
                    examples = @ExampleObject(name = "對話範例", value = """
                            {
                              "message": "請把工單 12 轉派到網路組"
                            }""")))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "回覆成功；action 為 null 表示沒有呼叫轉派"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_FAILED：message 空白或超過 2000 字"),
            @ApiResponse(responseCode = "401", description = "UNAUTHORIZED：未帶 Token 或 Token 無效"),
            @ApiResponse(responseCode = "403", description = "FORBIDDEN：沒有或帶了兩個以上業務角色"),
            @ApiResponse(responseCode = "503", description = "AI_UNAVAILABLE：模型呼叫失敗或逾時，且未執行任何操作")
    })
    public ChatReply chat(
            @Valid @RequestBody ChatRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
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
