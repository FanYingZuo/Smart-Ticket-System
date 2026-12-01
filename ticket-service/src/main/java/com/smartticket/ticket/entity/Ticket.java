package com.smartticket.ticket.entity;

import com.smartticket.ticket.config.BusinessTimeZone;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "tickets")
@Getter
@Setter
@NoArgsConstructor
public class Ticket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    private String category;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Priority priority;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TicketStatus status;

    private String suggestedTeam;

    private String assignedTeam;

    private Long assigneeId;

    // 開單人：Keycloak 使用者 ID，即 Token 的 sub（architecture.md 8.1）；建單後不變
    @Column(nullable = false, updatable = false, length = 36)
    private String requesterId;

    private LocalDateTime responseDueAt;

    private LocalDateTime resolutionDueAt;

    @Column(nullable = false)
    private Long pausedMinutes = 0L;

    // 首次進入 Assigned 時寫入
    private LocalDateTime respondedAt;

    // 進入 Resolved 時寫入
    private LocalDateTime resolvedAt;

    private Boolean responseBreached;

    private Boolean resolutionBreached;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @Version
    private Long version;

    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @OrderBy("changedAt ASC")
    private List<StatusTransition> statusTransitions = new ArrayList<>();

    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @OrderBy("enteredAt ASC")
    private List<PauseHistory> pauseHistories = new ArrayList<>();

    // 時間一律以 Asia/Taipei 當地時間取得（architecture.md 3.3），不依賴 JVM 預設時區
    @PrePersist
    protected void onCreate() {
        LocalDateTime now = BusinessTimeZone.now();
        // 呼叫端已指定建單時間（例如依注入的 Clock 取得）時沿用，SLA 起算點才會與到期時間計算一致
        if (createdAt == null) {
            // 截到微秒，與 Service 取得的轉移時間及資料庫精度一致
            createdAt = now.truncatedTo(ChronoUnit.MICROS);
        }
        updatedAt = now;
        if (status == null) {
            status = TicketStatus.OPEN;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = BusinessTimeZone.now();
    }
}
