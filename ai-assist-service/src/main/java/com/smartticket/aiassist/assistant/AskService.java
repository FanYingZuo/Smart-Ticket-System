package com.smartticket.aiassist.assistant;

import com.smartticket.aiassist.config.ModelCallDiagnostics;
import com.smartticket.aiassist.config.ModelCallException;
import com.smartticket.aiassist.jev.JevAnswerabilityService;
import com.smartticket.aiassist.jev.JevAnswerabilityService.Verdict;
import com.smartticket.aiassist.jev.JevEvidence;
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
 * RAG 問答（architecture.md 5.1「RAG 問答」、5.4）。檢索交給 kb-service；「是否足以回答」由 Jev 判斷
 * （{@link JudgedBy#JEV}）：
 * <ul>
 *   <li>Jev 判斷的對象是全部 Top-K 檢索結果。可以回答時，交給模型、列為來源的也是這同一組，不再套相關度門檻；
 *       不能回答時回「找不到」，不呼叫模型。</li>
 *   <li>Jev 未設定金鑰、逾時或失敗時（已由 {@link JevAnswerabilityService} 記降級事件），退回相關度門檻
 *       {@code ai.rag.similarity-threshold}：只保留 score ≥ 門檻的結果，{@link JudgedBy#THRESHOLD}。</li>
 *   <li>沒有任何檢索結果時直接回找不到（{@link JudgedBy#NO_RESULTS}），不呼叫 Jev 與模型。</li>
 * </ul>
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
    private final JevAnswerabilityService jev;
    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "ai-ask");
        t.setDaemon(true);
        return t;
    });

    public AskService(ChatModel chatModel, KbSearchClient kbSearchClient, RagProperties properties,
                      JevAnswerabilityService jev) {
        this.chatClient = ChatClient.create(chatModel);
        this.kbSearchClient = kbSearchClient;
        this.properties = properties;
        this.jev = jev;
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
        // 排序在這裡明確做，不依賴 kb-service 的順序
        List<SearchHit> bySimilarity = hits.stream()
                .sorted(Comparator.comparingDouble(SearchHit::score).reversed())
                .toList();

        // 先請 Jev 判斷全部 Top-K 結果（architecture.md 5.4）；Jev 失敗時才退回相關度門檻
        Verdict verdict = jev.judge(question, toEvidences(bySimilarity));
        if (verdict == Verdict.ANSWERABLE) {
            // 交給模型與列為來源的是同一組全部結果，不再套相關度門檻
            return answer(question, bySimilarity, JudgedBy.JEV);
        }
        if (verdict == Verdict.NOT_ANSWERABLE) {
            return notAnswered(JudgedBy.JEV);
        }
        // Verdict.UNAVAILABLE：Jev 失敗（降級事件已記錄），退回相關度門檻；門檻為含等號（score ≥ 門檻）
        List<SearchHit> kept = bySimilarity.stream()
                .filter(hit -> hit.score() >= properties.similarityThreshold())
                .toList();
        if (kept.isEmpty()) {
            return notAnswered(JudgedBy.THRESHOLD);
        }
        return answer(question, kept, JudgedBy.THRESHOLD);
    }

    private AskReply answer(String question, List<SearchHit> hitsSortedByScore, JudgedBy judgedBy) {
        String answer = callModel(RAG_SYSTEM_PROMPT, buildRagMessage(question, hitsSortedByScore));
        return new AskReply(true, answer, sources(hitsSortedByScore), judgedBy);
    }

    /** 轉成送給 Jev 的檢索結果；內容保持完整，字數上限由轉換類別處理，交給模型的 prompt 仍是完整內容。 */
    private static List<JevEvidence> toEvidences(List<SearchHit> hits) {
        return hits.stream()
                .map(hit -> new JevEvidence(hit.sourceType(), hit.sourceId(), hit.title(), hit.content()))
                .toList();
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
