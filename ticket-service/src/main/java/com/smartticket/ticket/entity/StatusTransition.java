package com.smartticket.ticket.entity;

import com.smartticket.ticket.config.BusinessTimeZone;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "status_transitions")
@Getter
@Setter
@NoArgsConstructor
public class StatusTransition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TicketStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TicketStatus toStatus;

    @Column(nullable = false)
    private String changedBy;

    @Column(nullable = false)
    private LocalDateTime changedAt;

    private String reason;

    @PrePersist
    protected void onCreate() {
        if (changedAt == null) {
            // 與 Ticket 相同，以 Asia/Taipei 當地時間取得，截到微秒與資料庫精度一致
            changedAt = BusinessTimeZone.now().truncatedTo(ChronoUnit.MICROS);
        }
    }
}
