package com.smartticket.ticket.triage;

/**
 * {@code POST /internal/triage} 的回應中本服務採用的欄位，尚未檢查內容；缺少或不是字串時為 null。
 * estimatedHours 只在 ai-assist-service 檢查，不存檔（architecture.md 5.1）。
 */
public record TriageResponse(String category, String priority, String suggestedTeam) {
}
