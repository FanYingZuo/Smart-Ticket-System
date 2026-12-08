package com.smartticket.aiassist.assistant;

import com.smartticket.aiassist.config.ModelCallDiagnostics;
import com.smartticket.aiassist.config.ModelCallException;
import com.smartticket.aiassist.web.ApiException;
import com.smartticket.aiassist.web.RequestIdValve;
import jakarta.annotation.PreDestroy;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * RAG 問答（architecture.md 5.1「RAG 問答」）。檢索交給 kb-service，「是否足以回答」以相關度門檻判斷
 * （Jev (c) 上線前）。只有門檻以上的結果會交給模型，來源也只取自這些結果。
 * log 不記問題、回答與檢索內容。
 */
@Slf4j
@Service
public class AskService {

    private static final String CHAT_SYSTEM_PROMPT = "你是 IT 服務台的助理，請用繁體中文回答使用者的問題。";

    private static final String RAG_SYSTEM_PROMPT = """
            你是 IT 服務台的知識庫問答助理。
            規則：
            1. 只根據使用者訊息中「參考內容」的資訊回答，不可使用參考內容以外的知識。
            2. 一律使用繁體中文回答。
            3. 若參考內容不足以回答問題，請明確說明知識庫中找不到相關內容，不要猜測。
            4. 不得自行編造來源、文章名稱或工單編號。
            """;

    private final ChatClient chatClient;
    private final KbSearchClient kbSearchClient;
    private final RagProperties properties;
    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "ai-ask");
        t.setDaemon(true);
        return t;
    });

    public AskService(ChatModel chatModel, KbSearchClient kbSearchClient, RagProperties properties) {
        this.chatClient = ChatClient.create(chatModel);
        this.kbSearchClient = kbSearchClient;
        this.properties = properties;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * @param useRag     false 時不檢索，直接由模型回答（呼叫端須已確認為 ADMIN）
     * @param accessToken 呼叫者的 Token，轉傳給 kb-service
     */
    public AskReply ask(String question, boolean useRag, String accessToken) {
        if (!useRag) {
            String answer = callModel(CHAT_SYSTEM_PROMPT, question);
            return new AskReply(true, answer, List.of(), JudgedBy.DISABLED);
        }
        String requestId = MDC.get(RequestIdValve.MDC_KEY);
        List<SearchHit> hits = kbSearchClient.search(question, properties.topK(), accessToken, requestId);
        if (hits.isEmpty()) {
            return notAnswered(JudgedBy.NO_RESULTS);
        }
        // 門檻為含等號（score ≥ 門檻）；排序在這裡明確做，不依賴 kb-service 的順序
        List<SearchHit> kept = hits.stream()
                .filter(hit -> hit.score() >= properties.similarityThreshold())
                .sorted(Comparator.comparingDouble(SearchHit::score).reversed())
                .toList();
        if (kept.isEmpty()) {
            return notAnswered(JudgedBy.THRESHOLD);
        }
        String answer = callModel(RAG_SYSTEM_PROMPT, buildRagMessage(question, kept));
        return new AskReply(true, answer, sources(kept), JudgedBy.THRESHOLD);
    }

    private AskReply notAnswered(JudgedBy judgedBy) {
        return new AskReply(false, properties.noAnswerMessage(), List.of(), judgedBy);
    }

    /** 來源依 score 由高到低，同一來源（sourceType + sourceId）只列一次，取分數最高的那筆。 */
    static List<AskReply.Source> sources(List<SearchHit> keptSortedByScore) {
        Map<String, AskReply.Source> bySource = new LinkedHashMap<>();
        for (SearchHit hit : keptSortedByScore) {
            bySource.putIfAbsent(hit.sourceType() + ":" + hit.sourceId(),
                    new AskReply.Source(hit.sourceType(), hit.sourceId(), hit.title(), hit.score()));
        }
        return List.copyOf(bySource.values());
    }

    static String buildRagMessage(String question, List<SearchHit> keptSortedByScore) {
        StringBuilder message = new StringBuilder("參考內容：\n");
        for (int i = 0; i < keptSortedByScore.size(); i++) {
            SearchHit hit = keptSortedByScore.get(i);
            message.append('[').append(i + 1).append("] 標題：")
                    .append(Objects.toString(hit.title(), "")).append('\n')
                    .append(Objects.toString(hit.content(), "")).append("\n\n");
        }
        return message.append("使用者問題：").append(question).toString();
    }

    /** 模型呼叫在另一個執行緒，帶過 MDC 讓 request id 也出現在這段期間的 log。失敗丟 503 AI_UNAVAILABLE。 */
    private String callModel(String systemPrompt, String userMessage) {
        Map<String, String> context = MDC.getCopyOfContextMap();
        Future<String> future = executor.submit(() -> {
            if (context != null) {
                MDC.setContextMap(context);
            }
            try {
                return ModelCallDiagnostics.call(() -> chatClient.prompt()
                        .system(systemPrompt)
                        .user(userMessage)
                        .call()
                        .content());
            } finally {
                MDC.clear();
            }
        });

        String content = null;
        String failure = null;
        try {
            content = future.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            failure = "TIMEOUT";
        } catch (ExecutionException e) {
            failure = "CALL_ERROR, " + (e.getCause() instanceof ModelCallException modelError
                    ? modelError.detail()
                    : "exception=" + e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "INTERRUPTED";
        }
        if (failure == null && (content == null || content.isBlank())) {
            failure = "EMPTY_RESPONSE";
        }
        if (failure != null) {
            log.warn("AI 問答模型呼叫失敗：reason={}", failure);
            String reply = "AI 服務暫時無法使用";
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE", reply,
                    reply + "（失敗類型 " + failure + "）");
        }
        return content.strip();
    }
}
