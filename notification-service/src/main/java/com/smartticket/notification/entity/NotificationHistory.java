package com.smartticket.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 通知歷程：每個已處理的工單狀態轉移事件一筆。{@code event_id} 唯一，重複投遞的事件不會重複寫入。
 * 時間欄位皆為 Asia/Taipei 當地時間。資料表由 Hibernate 依本類別建立（與其他服務相同）。
 */
@Entity
@Table(name = "notification_histories",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_histories_event_id", columnNames = "event_id"))
@Getter
@Setter
@NoArgsConstructor
public class NotificationHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 事件 ID（UUID），冪等的依據 */
    @Column(name = "event_id", nullable = false, length = 36)
    private String eventId;

    @Column(nullable = false)
    private Long ticketId;

    @Column(nullable = false, length = 20)
    private String fromStatus;

    @Column(nullable = false, length = 20)
    private String toStatus;

    /** 操作者（工程師帳號或 SYSTEM） */
    @Column(nullable = false)
    private String changedBy;

    /** 狀態轉移發生的時間（取自事件） */
    @Column(nullable = false)
    private LocalDateTime changedAt;

    /** 觸發轉移的請求 ID；沒有請求時為 null */
    @Column(length = 64)
    private String requestId;

    /** 通知內容 */
    @Column(nullable = false, length = 500)
    private String content;

    /** 本服務寫入這筆通知的時間 */
    @Column(nullable = false)
    private LocalDateTime createdAt;
}
