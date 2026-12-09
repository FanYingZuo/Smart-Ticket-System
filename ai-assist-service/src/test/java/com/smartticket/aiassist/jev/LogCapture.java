package com.smartticket.aiassist.jev;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;

/**
 * 測試用：攔截 {@code com.smartticket.aiassist.jev} 套件的 log，檢查層級、marker 與內容（不依賴 System.out）。
 * 只掛在這個套件的 logger 上，其他測試或背景執行緒寫出的 log 不會混進來。
 */
final class LogCapture implements AutoCloseable {

    private final Logger target = (Logger) LoggerFactory.getLogger(LogCapture.class.getPackageName());
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    LogCapture() {
        appender.start();
        target.addAppender(appender);
    }

    List<ILoggingEvent> events() {
        return List.copyOf(appender.list);
    }

    /** 所有紀錄的格式化文字（含參數），用來檢查是否含有不該出現的內容。 */
    String text() {
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
    }

    @Override
    public void close() {
        target.detachAppender(appender);
        appender.stop();
    }
}
