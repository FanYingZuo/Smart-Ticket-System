package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Priority;

/**
 * 建單要寫入的分類欄位（architecture.md 8.1「分類欄位說明」）。
 *
 * @param category      可為 null（只在採用請求值時）
 * @param suggestedTeam AI 建議的組別，只供顯示；採用請求值時為 null
 */
public record TicketClassification(Priority priority, String category, String suggestedTeam) {
}
