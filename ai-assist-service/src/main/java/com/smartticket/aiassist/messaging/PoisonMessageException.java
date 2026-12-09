package com.smartticket.aiassist.messaging;

/**
 * 訊息本身無法處理（內容為空、不是合法 JSON、缺少必要欄位、欄位型別不符等）。重試不會有不同結果，
 * 因此不重試，直接進死信佇列（見 {@link ConsumerRetry}）。
 * 訊息文字只寫本系統自訂的說明，不含原始內容或第三方例外的原文。
 */
public class PoisonMessageException extends RuntimeException {

    public PoisonMessageException(String message) {
        super(message);
    }
}
