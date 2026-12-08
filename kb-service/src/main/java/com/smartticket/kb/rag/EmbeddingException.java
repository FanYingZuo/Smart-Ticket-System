package com.smartticket.kb.rag;

/**
 * embedding 模型呼叫失敗（金鑰未設定、網路、逾時等）。訊息只寫類型，不含輸入內容（architecture.md 4.2）。
 */
public class EmbeddingException extends RuntimeException {

    public EmbeddingException(String message, Throwable cause) {
        super(message, cause);
    }
}
