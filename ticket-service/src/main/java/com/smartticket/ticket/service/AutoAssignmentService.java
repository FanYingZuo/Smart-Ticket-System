package com.smartticket.ticket.service;

import com.smartticket.ticket.assignment.AssignmentProperties;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 規則式自動分派（architecture.md 3.4）：建單的同一個交易內同步執行，只查本地資料。
 * <p>
 * 狀態轉移（Open → Assigned、changed_by = SYSTEM、responded_at 與回應逾期判定、歷程與提交後事件）
 * 一律沿用 {@link TicketTransitionService}，這裡不重複實作。使用者不能經 API 觸發本流程。
 * <p>
 * 建單流程注意事項：日後建單 Service 必須在「儲存工單的同一個交易」內呼叫 {@link #assign}，
 * 且先寫入 category；不可在交易提交後另開交易呼叫，否則建單與分派不再原子，也會干擾提交後事件的順序。
 * 組別內沒有工程師而維持 Open 的工單，由 {@link UnassignedTicketRetrier} 於服務啟動完成時補分派。
 */
@Service
@RequiredArgsConstructor
public class AutoAssignmentService {

    /** 系統動作的操作者（architecture.md 9.3）。 */
    static final String SYSTEM = "SYSTEM";

    /** 未結案：ASSIGNED 與 PENDING，不含 RESOLVED、CLOSED。 */
    static final Collection<TicketStatus> UNFINISHED = List.of(TicketStatus.ASSIGNED, TicketStatus.PENDING);

    private static final Logger LOG = LoggerFactory.getLogger(AutoAssignmentService.class);

    private final AssignmentProperties properties;
    private final TicketRepository ticketRepository;
    private final TicketTransitionService transitionService;

    /**
     * 為已儲存（有 id）、狀態為 OPEN 的工單挑組別與工程師並指派；須在建單的交易內呼叫。
     * 找不到可指派的工程師時工單維持 OPEN，只記一行 WARN（request id 由 log 格式帶出）。
     *
     * @return 已指派時為 true；維持 OPEN 時為 false
     */
    @Transactional
    public boolean assign(Ticket ticket) {
        String category = ticket.getCategory();
        String team = properties.categoryTeams().get(category == null ? "" : category);
        boolean usedDefault = false;
        if (category == null || team == null || team.isBlank()) {
            team = properties.defaultTeam();
            usedDefault = true;
        }
        if (team == null) {
            // 預設組別未設定：不猜組別，工單維持 Open
            LOG.warn("自動分派略過：沒有對應組別且未設定預設組別，工單維持 OPEN，ticketId={}", ticket.getId());
            return false;
        }

        Optional<Long> engineerId = pickEngineer(properties.teams().getOrDefault(team, List.of()));
        if (engineerId.isEmpty()) {
            LOG.warn("自動分派略過：組別內沒有工程師，工單維持 OPEN，ticketId={} team={}", ticket.getId(), team);
            return false;
        }

        // 取交易內的受管實體寫入，避免傳入的是已脫離的物件而寫入遺失
        Ticket managed = ticketRepository.findById(ticket.getId()).orElse(ticket);
        managed.setAssignedTeam(team);
        managed.setAssigneeId(engineerId.get());
        String reason = usedDefault
                ? "系統自動分派（使用預設組別 " + team + "）"
                : "系統自動分派";
        transitionService.transitionWithoutPermissionCheck(
                ticket.getId(), TicketStatus.ASSIGNED, reason, SYSTEM);
        return true;
    }

    /** 未結案工單數最少者；數量相同挑 engineer_id 最小。 */
    Optional<Long> pickEngineer(List<Long> engineerIds) {
        Long best = null;
        long bestCount = Long.MAX_VALUE;
        for (Long id : engineerIds.stream().sorted().toList()) {
            long count = ticketRepository.countByAssigneeIdAndStatusIn(id, UNFINISHED);
            if (count < bestCount) {
                best = id;
                bestCount = count;
            }
        }
        return Optional.ofNullable(best);
    }
}
