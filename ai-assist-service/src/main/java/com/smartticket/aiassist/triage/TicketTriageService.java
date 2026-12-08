package com.smartticket.aiassist.triage;

import com.smartticket.aiassist.config.ModelCallDiagnostics;
import com.smartticket.aiassist.config.ModelCallException;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.stereotype.Service;

/**
 * 工單自動分類（architecture.md 3.4、5.1、6.3）。
 * AI 回應一律驗證後才回傳；逾時、呼叫錯誤、解析失敗、驗證不過都回傳 failed 結果，不丟例外。
 * 本服務不寫資料庫，呼叫端自行決定是否採用結果。
 */
@Slf4j
@Service
public class TicketTriageService {

    static final String PROMPT_TEMPLATE = """
            你是 IT 服務台的工單分類助理。請依下列工單的標題與描述判斷分類。

            工單標題：{title}
            工單描述：{description}

            可選類別（category 只能從中選一個）：{categories}
            不屬於任何專責類別時，category 選 OTHER，不要硬套其他類別。
            可選組別（suggestedTeam 只能從中選一個）：{teams}
            優先級（priority）只能是 P1、P2、P3 其中之一，P1 最緊急。
            estimatedHours 為預估處理工時（小時），必須是正數。

            {format}
            """;

    private static final List<String> PRIORITIES = List.of("P1", "P2", "P3");

    private final ChatModel chatModel;
    private final TriageProperties properties;
    private final BeanOutputConverter<TicketTriage> converter = new BeanOutputConverter<>(TicketTriage.class);
    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "ai-triage");
        t.setDaemon(true);
        return t;
    });

    public TicketTriageService(ChatModel chatModel, TriageProperties properties) {
        this.chatModel = chatModel;
        this.properties = properties;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public TriageResult triage(String title, String description) {
        Prompt prompt = buildPrompt(title, description);
        String content;
        try {
            content = callModel(prompt);
        } catch (TimeoutException e) {
            return fail(TriageFailure.TIMEOUT, null);
        } catch (ModelCallException e) {
            return fail(TriageFailure.CALL_ERROR, e.detail());
        } catch (Exception e) {
            return fail(TriageFailure.CALL_ERROR, exceptionName(e));
        }
        if (content == null || content.isBlank()) {
            return fail(TriageFailure.PARSE_ERROR, null);
        }
        TicketTriage parsed;
        try {
            parsed = converter.convert(content);
        } catch (Exception e) {
            return fail(TriageFailure.PARSE_ERROR, exceptionName(e));
        }
        TicketTriage validated = validate(parsed);
        if (validated == null) {
            return fail(TriageFailure.INVALID_RESPONSE, null);
        }
        return TriageResult.success(validated);
    }

    Prompt buildPrompt(String title, String description) {
        return new PromptTemplate(PROMPT_TEMPLATE).create(Map.of(
                "title", title == null ? "" : title,
                "description", description == null ? "" : description,
                "categories", String.join("、", properties.categories()),
                "teams", String.join("、", properties.teams()),
                "format", converter.getFormat()));
    }

    private String callModel(Prompt prompt) throws Exception {
        // 模型呼叫在另一個執行緒，帶過 MDC 讓這段期間的 log 也有 request id（architecture.md 4.2）
        Map<String, String> context = MDC.getCopyOfContextMap();
        CompletableFuture<String> future = CompletableFuture.supplyAsync(() -> {
            if (context != null) {
                MDC.setContextMap(context);
            }
            try {
                ChatResponse response = ModelCallDiagnostics.call(() -> chatModel.call(prompt));
                if (response == null || response.getResult() == null) {
                    return null;
                }
                AssistantMessage output = response.getResult().getOutput();
                return output == null ? null : output.getText();
            } finally {
                MDC.clear();
            }
        }, executor);
        try {
            return future.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    /** 驗證並正規化（大小寫對齊白名單）；不合格回傳 null。 */
    private TicketTriage validate(TicketTriage t) {
        if (t == null) {
            return null;
        }
        String priority = t.priority() == null ? "" : t.priority().trim().toUpperCase(Locale.ROOT);
        if (!PRIORITIES.contains(priority)) {
            return null;
        }
        String category = match(properties.categories(), t.category());
        String team = match(properties.teams(), t.suggestedTeam());
        if (category == null || team == null) {
            return null;
        }
        Double hours = t.estimatedHours();
        if (hours == null || hours.isNaN() || hours.isInfinite()
                || hours <= 0 || hours > properties.maxEstimatedHours()) {
            return null;
        }
        return new TicketTriage(category, priority, team, hours);
    }

    private static String match(List<String> whitelist, String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return whitelist.stream().filter(w -> w.equalsIgnoreCase(v)).findFirst().orElse(null);
    }

    private static String exceptionName(Exception e) {
        return "exception=" + e.getClass().getSimpleName();
    }

    /** WARN 只記原因代碼、狀態碼與例外類別名，不含工單內容、例外訊息（可能夾帶請求內容或金鑰）。 */
    private TriageResult fail(TriageFailure reason, String detail) {
        log.warn("AI 工單分類失敗：reason={}{}", reason, detail == null ? "" : ", " + detail);
        return TriageResult.failed(reason, detail);
    }
}
