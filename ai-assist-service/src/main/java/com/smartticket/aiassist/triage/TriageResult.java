package com.smartticket.aiassist.triage;

/**
 * 分類結果：成功帶 triage，失敗帶原因；呼叫端據此 fallback，不會收到例外。
 * detail 為失敗的補充說明（只含狀態碼與例外類別名稱，可寫進 log），沒有時為 null。
 */
public record TriageResult(TicketTriage triage, TriageFailure failure, String detail) {

    public static TriageResult success(TicketTriage triage) {
        return new TriageResult(triage, null, null);
    }

    public static TriageResult failed(TriageFailure failure, String detail) {
        return new TriageResult(null, failure, detail);
    }

    public boolean isSuccess() {
        return triage != null;
    }
}
