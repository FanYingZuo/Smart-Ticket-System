package com.smartticket.aiassist.jev;

/**
 * Jev 呼叫本身失敗（逾時、非 2xx、連線錯誤）。訊息固定，不含 Jev 回傳原文或金鑰。
 */
public class JevCallException extends RuntimeException {

    private final JevFailureType failureType;

    public JevCallException(JevFailureType failureType) {
        super(failureType.name());
        this.failureType = failureType;
    }

    public JevFailureType failureType() {
        return failureType;
    }
}
