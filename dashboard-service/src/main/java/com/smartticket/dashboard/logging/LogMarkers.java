package com.smartticket.dashboard.logging;

import org.slf4j.Marker;
import org.slf4j.MarkerFactory;

/** log 分層用的 SLF4J marker（architecture.md 4.2），由 {@link com.smartticket.dashboard.logging.ImportantLogFilter} 判定重要層。 */
public final class LogMarkers {

    /** 層級低於 ERROR、但仍須寫入重要層的紀錄（例如 401、403） */
    public static final Marker IMPORTANT = MarkerFactory.getMarker("IMPORTANT");

    private LogMarkers() {
    }
}
