package com.smartticket.ticket.triage;

/**
 * 分類呼叫失敗。刻意不保留原始例外：框架例外的原文可能夾帶回應內容、Token 或連線資訊（architecture.md 4.2）。
 */
public class TriageCallException extends RuntimeException {

    private final TriageFailure failure;

    public TriageCallException(TriageFailure failure) {
        super(failure.name(), null, false, false);
        this.failure = failure;
    }

    public TriageFailure failure() {
        return failure;
    }
}
