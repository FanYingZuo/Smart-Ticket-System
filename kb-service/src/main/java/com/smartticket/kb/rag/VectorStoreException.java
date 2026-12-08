package com.smartticket.kb.rag;

/**
 * Chroma 不可用或呼叫失敗（連不上、逾時、非 2xx 等）。訊息只寫操作名稱，不含 Chroma 回應原文。
 */
public class VectorStoreException extends RuntimeException {

    public VectorStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
