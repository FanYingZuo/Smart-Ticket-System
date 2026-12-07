package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 工單與其歷程的查詢（architecture.md 4.1、9.1）。ENGINEER、ADMIN 可查全部；
 * EMPLOYEE 與沒有業務角色的呼叫者只能查自己開的工單。帶多個業務角色一律在查詢資料之前拒絕。
 */
@Service
@RequiredArgsConstructor
public class TicketQueryService {

    /** 限 ENGINEER、ADMIN 的篩選參數名稱。 */
    private static final List<String> RESTRICTED_FILTERS = List.of("needsEscalation", "securityIncident");

    private final TicketRepository ticketRepository;
    private final StatusTransitionRepository statusTransitionRepository;
    private final PauseHistoryRepository pauseHistoryRepository;

    /** 回應是否提供 Jev 的分數與標記。 */
    public boolean canViewJevResult(TicketCaller caller) {
        caller.requireAtMostOneBusinessRole();
        return caller.isEngineerOrAdmin();
    }

    /**
     * 清單查詢的權限檢查，須在解析參數值之前呼叫；只看名稱，不看值是否合法。
     *
     * @param parameterNames 請求帶的查詢參數名稱
     * @param sortFields     sort 參數指定的欄位名稱
     * @throws BusinessException FORBIDDEN
     */
    public void requireSearchPermission(Collection<String> parameterNames, Collection<String> sortFields,
                                        TicketCaller caller) {
        boolean restricted = RESTRICTED_FILTERS.stream().anyMatch(parameterNames::contains)
                || sortFields.stream().anyMatch(name -> TicketSortField.fromProperty(name)
                        .map(TicketSortField::isJevScore)
                        .orElse(false));
        requireAllowedQuery(restricted, caller);
    }

    /** 依條件分頁查詢呼叫者看得到的工單；一律再以 id 遞減作為次要排序。 */
    @Transactional(readOnly = true)
    public Page<Ticket> search(TicketSearchCriteria criteria, TicketCaller caller) {
        requireAllowedQuery(criteria.needsEscalation() != null || criteria.securityIncident() != null
                || criteria.sortField().isJevScore(), caller);
        // 排序寫在 Specification 內（需要 CASE 運算式），分頁物件不可另帶排序，否則會覆蓋掉
        return ticketRepository.findAll(specification(criteria, caller),
                PageRequest.of(criteria.page(), criteria.size()));
    }

    /** @throws BusinessException 多個業務角色、找不到工單或不是自己的工單 */
    @Transactional(readOnly = true)
    public Ticket get(Long ticketId, TicketCaller caller) {
        return findVisible(ticketId, caller);
    }

    /** 狀態轉移歷程，由舊到新。 */
    @Transactional(readOnly = true)
    public List<StatusTransition> transitions(Long ticketId, TicketCaller caller) {
        findVisible(ticketId, caller);
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAscIdAsc(ticketId);
    }

    /** 停表歷程，由舊到新。 */
    @Transactional(readOnly = true)
    public List<PauseHistory> pauses(Long ticketId, TicketCaller caller) {
        findVisible(ticketId, caller);
        return pauseHistoryRepository.findByTicketIdOrderByEnteredAtAscIdAsc(ticketId);
    }

    private static void requireAllowedQuery(boolean usesRestricted, TicketCaller caller) {
        caller.requireAtMostOneBusinessRole();
        if (usesRestricted && !caller.isEngineerOrAdmin()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限使用此查詢條件");
        }
    }

    /** 檢查順序：多個業務角色、找不到工單、不是自己的工單。 */
    private Ticket findVisible(Long ticketId, TicketCaller caller) {
        caller.requireAtMostOneBusinessRole();
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "找不到工單 " + ticketId));
        if (!caller.isEngineerOrAdmin() && !caller.isRequesterOf(ticket)) {
            // 訊息不透露工單狀態、開單人或負責人
            throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限查詢此工單");
        }
        return ticket;
    }

    private static Specification<Ticket> specification(TicketSearchCriteria criteria, TicketCaller caller) {
        return (root, query, builder) -> {
            // 分頁的計數查詢也會經過這裡，計數查詢不可帶排序
            if (query.getResultType() != Long.class && query.getResultType() != long.class) {
                query.orderBy(orders(criteria, root, builder));
            }
            List<Predicate> predicates = new ArrayList<>();
            if (!caller.isEngineerOrAdmin()) {
                // 沒有 sub 的 Token 不是任何工單的開單人，查不到任何資料
                predicates.add(caller.userId() == null
                        ? builder.disjunction()
                        : builder.equal(root.get("requesterId"), caller.userId()));
            }
            addEquals(predicates, builder, root, "status", criteria.status());
            addEquals(predicates, builder, root, "priority", criteria.priority());
            addEquals(predicates, builder, root, "assignedTeam", criteria.assignedTeam());
            addEquals(predicates, builder, root, "assigneeId", criteria.assigneeId());
            // 以等號比對，false 不含 NULL（未判斷）
            addEquals(predicates, builder, root, "needsEscalation", criteria.needsEscalation());
            addEquals(predicates, builder, root, "securityIncident", criteria.securityIncident());
            return builder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private static void addEquals(List<Predicate> predicates, CriteriaBuilder builder, Root<Ticket> root,
                                  String property, Object value) {
        if (value != null) {
            predicates.add(builder.equal(root.get(property), value));
        }
    }

    private static List<Order> orders(TicketSearchCriteria criteria, Root<Ticket> root, CriteriaBuilder builder) {
        List<Order> orders = new ArrayList<>();
        Path<Object> path = root.get(criteria.sortField().property());
        if (criteria.sortField().isJevScore()) {
            // MySQL 沒有 NULLS LAST：先依是否為 NULL 排序，升降冪都讓 NULL 在最後（architecture.md 6.5）
            Expression<Integer> nullRank = builder.<Integer>selectCase()
                    .when(builder.isNull(path), builder.literal(1))
                    .otherwise(builder.literal(0));
            orders.add(builder.asc(nullRank));
        }
        orders.add(criteria.direction().isAscending() ? builder.asc(path) : builder.desc(path));
        orders.add(builder.desc(root.get("id")));
        return orders;
    }
}
