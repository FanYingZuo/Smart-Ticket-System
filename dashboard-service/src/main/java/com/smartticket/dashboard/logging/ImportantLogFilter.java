package com.smartticket.dashboard.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;

import java.util.List;

/**
 * 重要層的篩選規則（architecture.md 4.2）：ERROR 以上，或帶有 {@link LogMarkers#IMPORTANT}。
 * 只看層級與 marker，不比對訊息文字，路徑等使用者可控的內容不會影響分層。
 */
public class ImportantLogFilter extends Filter<ILoggingEvent> {

    @Override
    public FilterReply decide(ILoggingEvent event) {
        if (event.getLevel().isGreaterOrEqual(Level.ERROR)) {
            return FilterReply.NEUTRAL;
        }
        List<Marker> markers = event.getMarkerList();
        if (markers != null && markers.stream().anyMatch(marker -> marker.contains(LogMarkers.IMPORTANT))) {
            return FilterReply.NEUTRAL;
        }
        return FilterReply.DENY;
    }
}
