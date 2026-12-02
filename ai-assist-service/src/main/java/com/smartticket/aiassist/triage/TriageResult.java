package com.smartticket.aiassist.triage;

/** 分類結果：成功帶 triage，失敗帶原因；呼叫端據此 fallback，不會收到例外。 */
public record TriageResult(TicketTriage triage, TriageFailure failure) {

    public static TriageResult success(TicketTriage triage) {
        return new TriageResult(triage, null);
    }

    public static TriageResult failed(TriageFailure failure) {
        return new TriageResult(null, failure);
    }

    public boolean isSuccess() {
        return triage != null;
    }
}
