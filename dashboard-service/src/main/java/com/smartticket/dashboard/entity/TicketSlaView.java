package com.smartticket.dashboard.entity;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * CQRS 讀取模型：每張工單一筆，由事件快照覆寫（architecture.md 8.4）。
 * 不對 ticket_db 建外鍵；ticket_id 只是工單的 ID。寫入規則見 TicketSlaViewService。
 */
@Entity
@Table(name = "ticket_sla_views", indexes = {
        @Index(name = "idx_ticket_sla_views_created_at", columnList = "created_at"),
        @Index(name = "idx_ticket_sla_views_assignee_id", columnList = "assignee_id")})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TicketSlaView {

    /** 工單 ID，不由本表產生。 */
    @Id
    @Column(name = "ticket_id", nullable = false)
    private Long ticketId;

    /** P1～P3 */
    @Column(name = "priority", length = 2, nullable = false)
    private String priority;

    @Column(name = "status", length = 20, nullable = false)
    private String status;

    @Column(name = "assigned_team", length = 255)
    private String assignedTeam;

    @Column(name = "assignee_id")
    private Long assigneeId;

    /** 工單建立時間（Asia/Taipei），統計期間依此篩選 */
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "responded_at")
    private LocalDateTime respondedAt;

    /** 重開時隨快照清空 */
    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "response_breached")
    private Boolean responseBreached;

    @Column(name = "resolution_breached")
    private Boolean resolutionBreached;

    /** 快照時的工單版本，用來丟棄舊事件 */
    @Column(name = "ticket_version", nullable = false)
    private Long ticketVersion;

    /** 最後一次以事件更新這一筆的時間（Asia/Taipei） */
    @Column(name = "synced_at", nullable = false)
    private LocalDateTime syncedAt;

    public TicketSlaView(Long ticketId, String priority, String status, String assignedTeam, Long assigneeId,
                         LocalDateTime createdAt, LocalDateTime respondedAt, LocalDateTime resolvedAt,
                         Boolean responseBreached, Boolean resolutionBreached, Long ticketVersion,
                         LocalDateTime syncedAt) {
        this.ticketId = ticketId;
        this.priority = priority;
        this.status = status;
        this.assignedTeam = assignedTeam;
        this.assigneeId = assigneeId;
        this.createdAt = createdAt;
        this.respondedAt = respondedAt;
        this.resolvedAt = resolvedAt;
        this.responseBreached = responseBreached;
        this.resolutionBreached = resolutionBreached;
        this.ticketVersion = ticketVersion;
        this.syncedAt = syncedAt;
    }
}
