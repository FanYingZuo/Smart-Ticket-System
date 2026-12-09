package com.smartticket.aiassist.logging;

import org.slf4j.Marker;
import org.slf4j.MarkerFactory;

/** log 分層用的 SLF4J marker（architecture.md 4.2）。 */
public final class LogMarkers {

    /** 層級低於 ERROR、但仍須寫入重要層的紀錄（例如 401、403、Jev 降級事件） */
    public static final Marker IMPORTANT = MarkerFactory.getMarker("IMPORTANT");

    private LogMarkers() {
    }
}
