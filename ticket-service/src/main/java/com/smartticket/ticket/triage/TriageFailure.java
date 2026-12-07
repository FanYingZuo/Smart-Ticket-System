package com.smartticket.ticket.triage;

/** 分類失敗類型。只有類型名稱會寫入 log。 */
public enum TriageFailure {

    /** 取不到 Client Credentials Token（含逾時、連不上、被拒） */
    TOKEN_UNAVAILABLE(true),
    /** ai-assist-service 回 401 或 403 */
    AUTH_REJECTED(true),
    TIMEOUT(false),
    CONNECTION_ERROR(false),
    /** 401、403 以外的非 200 回應 */
    HTTP_ERROR(false),
    /** 回應無法解析，或內容不符要求 */
    INVALID_RESPONSE(false),
    UNEXPECTED_ERROR(false);

    private final boolean configurationError;

    TriageFailure(boolean configurationError) {
        this.configurationError = configurationError;
    }

    /** 設定錯誤記 ERROR，其餘記 WARN（architecture.md 5.1）。 */
    public boolean isConfigurationError() {
        return configurationError;
    }
}
