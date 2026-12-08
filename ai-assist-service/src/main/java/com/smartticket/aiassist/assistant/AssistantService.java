package com.smartticket.aiassist.assistant;

import com.smartticket.aiassist.config.ModelCallDiagnostics;
import com.smartticket.aiassist.config.ModelCallException;
import com.smartticket.aiassist.triage.TriageProperties;
import com.smartticket.aiassist.web.ApiException;
import com.smartticket.aiassist.web.RequestIdValve;
import jakarta.annotation.PreDestroy;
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

/** 對話式操作（architecture.md 5.1 Function Calling）。log 不寫使用者訊息、模型輸出與 Token。 */
@Slf4j
@Service
public class AssistantService {

    static final String NO_ACTION_PREFIX = "（本次未執行任何操作）";

    private static final String SYSTEM_PROMPT = """
            你是 IT 工單系統的助理，唯一能做的操作是把工單轉派給另一組（呼叫 assignTicket）。
            可用組別代號：%s（general 一般、network 網路組、software 軟體組）。
            只有在使用者明確要求轉派且給了工單編號時才呼叫；缺資訊就詢問使用者；
            其他要求請說明你只能協助轉派。不可宣稱你做了任何沒有透過函式完成的事。
            """;

    private final ChatClient chatClient;
    private final TicketServiceClient ticketServiceClient;
    private final AssistantProperties properties;
    private final TriageProperties triageProperties;
    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "ai-assistant");
        t.setDaemon(true);
        return t;
    });

    public AssistantService(ChatModel chatModel, TicketServiceClient ticketServiceClient,
            AssistantProperties properties, TriageProperties triageProperties) {
        this.chatClient = ChatClient.create(chatModel);
        this.ticketServiceClient = ticketServiceClient;
        this.properties = properties;
        this.triageProperties = triageProperties;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public ChatReply chat(String message, String accessToken) {
        String requestId = MDC.get(RequestIdValve.MDC_KEY);
        AssignTicketTool tool = new AssignTicketTool(ticketServiceClient, triageProperties.teams(),
                message, accessToken, requestId);
        Future<String> future = executor.submit(() -> {
            if (requestId != null) {
                MDC.put(RequestIdValve.MDC_KEY, requestId);
            }
            try {
                return ModelCallDiagnostics.call(() -> chatClient.prompt()
                        .system(SYSTEM_PROMPT.formatted(String.join("、", triageProperties.teams())))
                        .user(message)
                        .tools(tool)
                        .call()
                        .content());
            } finally {
                MDC.remove(RequestIdValve.MDC_KEY);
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

        // 轉派已嘗試時，不論模型後續成敗都要回報實際結果
        AssignResult action = tool.close();
        if (failure != null) {
            log.warn("AI 對話呼叫失敗：reason={}", failure);
        }
        if (action != null) {
            return new ChatReply(action.message(), action);
        }
        if (failure != null || content == null || content.isBlank()) {
            String reply = "AI 服務暫時無法使用，未執行任何操作";
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE", reply,
                    reply + "（失敗類型 " + (failure == null ? "EMPTY_RESPONSE" : failure) + "）");
        }
        // 模型可能在沒呼叫函式時宣稱已完成，由程式標明實際上沒有執行
        return new ChatReply(NO_ACTION_PREFIX + content, null);
    }
}
