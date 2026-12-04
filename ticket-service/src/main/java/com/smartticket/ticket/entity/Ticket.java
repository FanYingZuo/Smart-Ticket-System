package com.smartticket.ticket.entity;

import com.smartticket.ticket.config.BusinessTimeZone;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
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

    // ---- Jev 判斷結果（architecture.md 5.2、5.3、8.1）----
    // 只由「Jev 判斷結果」訊息經 TicketRepository#updateJevResult 寫入，建單時一律為 NULL；
    // NULL 表示未判斷，不等於否（6.3）。
    // updatable = false：一般的實體更新（狀態轉移、分派、轉派）永遠不寫這五欄。否則轉移讀到工單後、提交前
    // 若 Jev 結果先寫入，提交時會把這五欄覆寫回讀到的舊值（lost update）。
    // 不產生 setter：程式只能經上述更新查詢寫入，使用者也無法經 API 修改。

    /** Jev 打分：處理難度 1.00～5.00 */
    @Setter(AccessLevel.NONE)
    @Column(precision = 3, scale = 2, updatable = false)
    private BigDecimal difficultyScore;

    /** Jev 打分：緊急程度 1.00～5.00 */
    @Setter(AccessLevel.NONE)
    @Column(precision = 3, scale = 2, updatable = false)
    private BigDecimal urgencyScore;

    /** Jev 打分：影響範圍 1.00～5.00 */
    @Setter(AccessLevel.NONE)
    @Column(precision = 3, scale = 2, updatable = false)
    private BigDecimal impactScore;

    /** Jev 標記：需要主管介入 */
    @Setter(AccessLevel.NONE)
    @Column(updatable = false)
    private Boolean needsEscalation;

    /** Jev 標記：疑似資安事件 */
    @Setter(AccessLevel.NONE)
    @Column(updatable = false)
    private Boolean securityIncident;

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
