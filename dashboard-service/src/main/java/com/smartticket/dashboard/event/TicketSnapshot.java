package com.smartticket.dashboard.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;

/**
 * 事件內附帶的工單快照（architecture.md 9.6）。不含 title、description。
 * 欄位以字串接收：狀態與優先級不依賴 ticket-service 的列舉，之後新增值時舊的消費端仍可解析；
 * 合法性在 TicketEventHandler 驗證。忽略未知欄位，供日後新增欄位時相容。
 *
 * @param version 快照時的工單版本（提交後的值，architecture.md 6.5），用來丟棄舊事件
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TicketSnapshot(
        String priority,
        String status,
        String assignedTeam,
        Long assigneeId,
        LocalDateTime createdAt,
        LocalDateTime respondedAt,
        LocalDateTime resolvedAt,
        Boolean responseBreached,
        Boolean resolutionBreached,
        Long version) {
}
