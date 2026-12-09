package com.smartticket.ticket.repository;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public interface TicketRepository extends JpaRepository<Ticket, Long>, JpaSpecificationExecutor<Ticket> {

    List<Ticket> findByStatus(TicketStatus status);

    List<Ticket> findByAssigneeId(Long assigneeId);

    List<Ticket> findByAssignedTeam(String assignedTeam);

    long countByAssigneeIdAndStatusNot(Long assigneeId, TicketStatus status);

    /** 工程師名下指定狀態的工單數（自動分派以 ASSIGNED、PENDING 計未結案）。 */
    /** 補分派用：OPEN 工單，依建單時間由舊到新（同時間依 id）。 */
    List<Ticket> findByStatusOrderByCreatedAtAscIdAsc(TicketStatus status);

    long countByAssigneeIdAndStatusIn(Long assigneeId, java.util.Collection<TicketStatus> statuses);

    /**
     * 7 天自動結案的候選工單 id（architecture.md 3.2）：目前為 RESOLVED，且歷程中「最近一次轉為 RESOLVED」的時間
     * 嚴格早於 {@code cutoff}（剛好等於 cutoff 的不選）。依該 Resolved 時間由舊到新，同時間依 id。
     * <p>
     * 只取 id，不載入工單內容（含 TEXT 欄位）；轉移時由 Service 在自己的交易內重新讀取。
     * 歷程中有多筆 RESOLVED（重開後再次 Resolved）時取最大的 changed_at。
     * RESOLVED 但歷程中沒有任何轉為 RESOLVED 的紀錄（資料不一致）不會被選中。
     * 只用 JPQL 與標準聚合，H2 與 MySQL 通用。
     *
     * @param cutoff 現在時間減去重開期限；changed_at 小於它即已超過期限
     */
    @Query("SELECT t.id FROM Ticket t JOIN t.statusTransitions h "
            + "WHERE t.status = com.smartticket.ticket.entity.TicketStatus.RESOLVED "
            + "AND h.toStatus = com.smartticket.ticket.entity.TicketStatus.RESOLVED "
            + "GROUP BY t.id "
            + "HAVING MAX(h.changedAt) < :cutoff "
            + "ORDER BY MAX(h.changedAt) ASC, t.id ASC")
    List<Long> findAutoCloseCandidateIds(@Param("cutoff") LocalDateTime cutoff);

    /**
     * 寫入 Jev 判斷結果（architecture.md 5.2、8.1）：以單一更新查詢只更新五個 Jev 欄位，null 照寫為 NULL（覆寫）。
     * 不經狀態機、不寫轉移歷程；批次更新不觸發 {@code @Version} 與 Auditing 的 {@code @LastModifiedDate}，因此不遞增 version、
     * 不更新 updated_at。這五欄在 {@link Ticket} 上為 {@code updatable = false}，一般的實體更新不會寫入，
     * 也就不會把這裡寫入的值覆寫回舊值。
     * <p>
     * 回傳值為符合條件的筆數：H2 與 MySQL Connector/J 預設（useAffectedRows=false）在值未改變時仍算 1，
     * 重複寫入同一結果不會被誤判為找不到工單。
     *
     * @return 更新的筆數；0 表示找不到工單
     */
    @Transactional
    @Modifying
    @Query("UPDATE Ticket t SET t.needsEscalation = :needsEscalation, t.securityIncident = :securityIncident, "
            + "t.difficultyScore = :difficultyScore, t.urgencyScore = :urgencyScore, t.impactScore = :impactScore "
            + "WHERE t.id = :ticketId")
    int updateJevResult(@Param("ticketId") Long ticketId,
                        @Param("needsEscalation") Boolean needsEscalation,
                        @Param("securityIncident") Boolean securityIncident,
                        @Param("difficultyScore") BigDecimal difficultyScore,
                        @Param("urgencyScore") BigDecimal urgencyScore,
                        @Param("impactScore") BigDecimal impactScore);
}
