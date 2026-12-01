package com.smartticket.ticket.service;

import com.smartticket.ticket.repository.WorkClosureRepository;
import com.smartticket.ticket.sla.SlaCalculator;
import com.smartticket.ticket.sla.TimeRange;
import com.smartticket.ticket.sla.WorkCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 取得套用目前臨時停班的 SLA 計算器（architecture.md 3.3）。所有 SLA 計算（含建單時的到期時間）都應由此取得。
 */
@Component
@RequiredArgsConstructor
public class SlaCalculatorProvider {

    private final WorkCalendar annualCalendar;
    private final WorkClosureRepository workClosureRepository;

    /**
     * 每次呼叫都重新讀取未取消的臨時停班，不快取，登記與取消因此立即生效。
     * 回傳的計算器固定使用這次讀到的資料：同一個事件內的多項計算應共用同一個回傳值，
     * 且不可保留到下一個事件使用。
     */
    public SlaCalculator current() {
        List<TimeRange> closures = workClosureRepository.findByCancelledAtIsNull().stream()
                .map(closure -> new TimeRange(closure.getStartsAt(), closure.getEndsAt()))
                .toList();
        return new SlaCalculator(annualCalendar.withClosures(closures));
    }
}
