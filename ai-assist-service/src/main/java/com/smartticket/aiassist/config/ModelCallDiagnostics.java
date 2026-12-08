package com.smartticket.aiassist.config;

import java.net.HttpRetryException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * 讓模型呼叫的失敗紀錄分得出原因（architecture.md 4.2「查錯目標」）。
 * 只取 HTTP 狀態碼與例外類別名稱；例外訊息、回應 body、header、請求內容與金鑰一律不取。
 *
 * <p>Spring AI 的例外只把狀態碼寫在訊息裡（訊息含供應商的回應內容），因此由 interceptor 另外記下狀態碼。
 * 模型的 HTTP 呼叫與 {@link #call} 在同一個執行緒，以 ThreadLocal 交接。
 */
public final class ModelCallDiagnostics {

    private static final ThreadLocal<Status> CURRENT = new ThreadLocal<>();

    private ModelCallDiagnostics() {
    }

    /** 執行模型呼叫；失敗時丟出帶安全說明的 {@link ModelCallException}。 */
    public static <T> T call(Supplier<T> modelCall) {
        Status status = new Status();
        CURRENT.set(status);
        try {
            return modelCall.get();
        } catch (RuntimeException e) {
            throw new ModelCallException(describe(e, status.value), e);
        } finally {
            CURRENT.remove();
        }
    }

    static ClientHttpRequestInterceptor interceptor() {
        return (request, body, execution) -> {
            Status status = CURRENT.get();
            if (status == null) {
                return execution.execute(request, body);
            }
            // 同一次模型呼叫可能送出多個請求，只保留最後一個的狀態
            status.value = null;
            ClientHttpResponse response = execution.execute(request, body);
            status.value = response.getStatusCode().value();
            return response;
        };
    }

    private static String describe(Throwable thrown, Integer status) {
        Integer code = status;
        Throwable root = thrown;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = thrown; current != null && seen.add(current); current = current.getCause()) {
            // 串流模式下 JDK 對部分回應（例如 401）改丟 HttpRetryException，狀態碼在例外上
            if (code == null && current instanceof HttpRetryException retry && retry.responseCode() > 0) {
                code = retry.responseCode();
            }
            root = current;
        }
        return "exception=" + thrown.getClass().getSimpleName()
                + (code == null ? "" : ", status=" + code)
                + ", rootCause=" + root.getClass().getSimpleName();
    }

    private static final class Status {
        private Integer value;
    }
}
