package com.smartticket.aiassist.assistant;

/**
 * 一次 assignTicket 呼叫的實際結果。
 *
 * @param success 是否已轉派
 * @param code    失敗代碼；成功時為 null。TICKET_SERVICE_UNAVAILABLE 表示結果不明
 * @param message 給使用者看的說明
 */
public record AssignResult(Long ticketId, String team, boolean success, String code, String message) {
}
