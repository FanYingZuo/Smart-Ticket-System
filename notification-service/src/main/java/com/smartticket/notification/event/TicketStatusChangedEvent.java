package com.smartticket.notification.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;

/**
 * ticket-service 發布的工單狀態轉移事件（JSON）。狀態以字串接收，不依賴 ticket-service 的列舉；
 * 之後新增欄位時舊的消費端仍可解析（忽略未知欄位）。
 *
 * @param eventId   事件唯一識別（UUID），用於冪等
 * @param changedAt Asia/Taipei 當地時間
 * @param requestId 觸發轉移的請求 ID，可能為 null
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TicketStatusChangedEvent(
        String eventId,
        Long ticketId,
        String fromStatus,
        String toStatus,
        String changedBy,
        LocalDateTime changedAt,
        String requestId) {
}
