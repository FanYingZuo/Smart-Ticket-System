package com.smartticket.ticket.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 臨時停班（architecture.md 3.3、8.1）。與工單無關聯，是全系統共用的日曆資料。
 * 誤登時只寫入取消者與時間，不刪除資料。時間皆為 Asia/Taipei 當地時間，由 Service 寫入。
 */
@Entity
@Table(name = "work_closures")
@Getter
@Setter
@NoArgsConstructor
public class WorkClosure {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private LocalDateTime startsAt;

    @Column(nullable = false)
    private LocalDateTime endsAt;

    @Column(nullable = false)
    private String reason;

    @Column(nullable = false, updatable = false)
    private String createdBy;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private String cancelledBy;

    // NULL 表示有效
    private LocalDateTime cancelledAt;
}
