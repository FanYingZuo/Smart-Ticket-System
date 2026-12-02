package com.smartticket.aiassist.triage;

/** 分類失敗原因（不含工單內容或例外訊息，可安全寫進 log）。 */
public enum TriageFailure {
    TIMEOUT,
    CALL_ERROR,
    PARSE_ERROR,
    INVALID_RESPONSE
}
