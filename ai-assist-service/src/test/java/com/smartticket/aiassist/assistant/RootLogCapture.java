package com.smartticket.aiassist.assistant;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.aiassist.logging.LogMarkers;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;

/**
 * 測試用：攔截 root logger 的所有 log（含問答、Jev、框架），檢查降級事件的層級、marker 與內容，
 * 以及「log 不含問題、檢索內容、Jev 回傳原文與金鑰」。
 */
final class RootLogCapture implements AutoCloseable {

    private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final String creatorThread = Thread.currentThread().getName();

    RootLogCapture() {
        appender.start();
        root.addAppender(appender);
    }

    List<ILoggingEvent> events() {
        return List.copyOf(appender.list);
    }

    /**
     * 帶重要標記的紀錄（降級事件寫入重要層的條件，architecture.md 4.2）。只取建立本物件的執行緒寫出的紀錄：
     * 問答的 Jev 判斷在呼叫端執行緒同步進行，這樣其他背景執行緒的紀錄不會混進來造成誤判。
     */
    List<ILoggingEvent> importantEvents() {
        return events().stream()
                .filter(e -> creatorThread.equals(e.getThreadName()))
                .filter(e -> e.getMarkerList() != null
                        && e.getMarkerList().stream().anyMatch(m -> m.contains(LogMarkers.IMPORTANT)))
                .toList();
    }

    /** 所有紀錄的格式化文字，含 logger 名稱與例外堆疊的類型與訊息。 */
    String text() {
        return events().stream().map(RootLogCapture::describe).collect(Collectors.joining("\n"));
    }

    private static String describe(ILoggingEvent event) {
        StringBuilder text = new StringBuilder(event.getLoggerName()).append(' ')
                .append(event.getFormattedMessage());
        if (event.getThrowableProxy() != null) {
            text.append(' ').append(event.getThrowableProxy().getClassName())
                    .append(' ').append(event.getThrowableProxy().getMessage());
        }
        return text.toString();
    }

    @Override
    public void close() {
        root.detachAppender(appender);
        appender.stop();
    }
}
