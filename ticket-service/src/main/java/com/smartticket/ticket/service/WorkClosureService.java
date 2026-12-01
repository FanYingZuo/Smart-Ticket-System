package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.WorkClosure;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.WorkClosureRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 臨時停班的登記、查詢與取消（architecture.md 3.3、4.1、9.1），限管理者。
 * 異動不回頭修改任何工單：已定案的結果不回溯修正，之後的判定由 {@link SlaCalculatorProvider} 讀到最新資料。
 */
@Service
@RequiredArgsConstructor
public class WorkClosureService {

    private final WorkClosureRepository workClosureRepository;
    private final Clock clock;

    /**
     * 臨時停班管理的權限。各操作都會自行檢查；另開放給 API 層在解析請求內容之前呼叫，
     * 讓沒有權限的呼叫者一律只收到 403。
     *
     * @throws BusinessException FORBIDDEN
     */
    public void requireManagementPermission(TicketCaller caller) {
        caller.requireAdmin();
    }

    /**
     * 登記臨時停班。過去的時段（補登）和與其他停班重疊的時段都允許。
     * 時間先截到微秒（資料庫保存精度）再判斷先後。
     *
     * @param reason 停班原因；必填與長度由呼叫端驗證
     * @throws BusinessException 權限不足，或結束時間沒有晚於開始時間
     */
    @Transactional
    public WorkClosure register(LocalDateTime startsAt, LocalDateTime endsAt, String reason, TicketCaller caller) {
        requireManagementPermission(caller);
        LocalDateTime start = toStoragePrecision(startsAt);
        LocalDateTime end = toStoragePrecision(endsAt);
        if (!end.isAfter(start)) {
            throw invalidField("endsAt", "須晚於 startsAt");
        }
        WorkClosure closure = new WorkClosure();
        closure.setStartsAt(start);
        closure.setEndsAt(end);
        closure.setReason(reason);
        closure.setCreatedBy(caller.username());
        closure.setCreatedAt(now());
        return workClosureRepository.save(closure);
    }

    /**
     * 查詢臨時停班。列出與查詢期間有重疊的紀錄，端點剛好相接不算重疊；from、to 皆可為 null（不限）。
     *
     * @param includeCancelled 是否包含已取消的紀錄
     * @throws BusinessException 權限不足，或兩者都給時 to 沒有晚於 from
     */
    @Transactional(readOnly = true)
    public Page<WorkClosure> search(LocalDateTime from, LocalDateTime to, boolean includeCancelled,
                                    Pageable pageable, TicketCaller caller) {
        requireManagementPermission(caller);
        LocalDateTime lower = from == null ? null : toStoragePrecision(from);
        LocalDateTime upper = to == null ? null : toStoragePrecision(to);
        if (lower != null && upper != null && !upper.isAfter(lower)) {
            throw invalidField("to", "須晚於 from");
        }
        return workClosureRepository.findAll(matching(lower, upper, includeCancelled), pageable);
    }

    /**
     * 取消誤登的臨時停班：寫入取消者與時間，不刪除資料。同一筆併發取消時只有一個成功。
     *
     * @throws BusinessException 權限不足、找不到紀錄或已取消
     */
    @Transactional
    public WorkClosure cancel(Long id, TicketCaller caller) {
        requireManagementPermission(caller);
        // 更新前不先讀取：直接以條件式更新決定誰成功，沒有更新到才查原因
        if (workClosureRepository.cancelIfActive(id, caller.username(), now()) == 0) {
            if (workClosureRepository.existsById(id)) {
                throw new BusinessException(ErrorCode.WORK_CLOSURE_ALREADY_CANCELLED,
                        "臨時停班 " + id + " 已取消，不可再取消");
            }
            throw notFound(id);
        }
        return workClosureRepository.findById(id).orElseThrow(() -> notFound(id));
    }

    private static Specification<WorkClosure> matching(LocalDateTime from, LocalDateTime to,
                                                       boolean includeCancelled) {
        return (root, query, builder) -> {
            List<Predicate> conditions = new ArrayList<>();
            if (from != null) {
                conditions.add(builder.greaterThan(root.<LocalDateTime>get("endsAt"), from));
            }
            if (to != null) {
                conditions.add(builder.lessThan(root.<LocalDateTime>get("startsAt"), to));
            }
            if (!includeCancelled) {
                conditions.add(builder.isNull(root.get("cancelledAt")));
            }
            return builder.and(conditions.toArray(Predicate[]::new));
        };
    }

    private LocalDateTime now() {
        return toStoragePrecision(BusinessTimeZone.now(clock));
    }

    private static LocalDateTime toStoragePrecision(LocalDateTime time) {
        return time.truncatedTo(ChronoUnit.MICROS);
    }

    private static BusinessException notFound(Long id) {
        return new BusinessException(ErrorCode.WORK_CLOSURE_NOT_FOUND, "找不到臨時停班 " + id);
    }

    private static BusinessException invalidField(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗", Map.of(field, message));
    }
}
