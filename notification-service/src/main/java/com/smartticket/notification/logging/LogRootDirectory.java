package com.smartticket.notification.logging;

import ch.qos.logback.core.PropertyDefinerBase;

import java.nio.file.Path;

/**
 * 決定 log 根目錄：{@code app.log.dir} 未設定或為空白時使用系統暫存目錄。
 * 不能只靠設定檔的預設值：{@code LOG_DIR} 設成空字串時視為「有值」，會讓 log 寫到檔案系統根目錄。
 */
public class LogRootDirectory extends PropertyDefinerBase {

    /** logback-spring.xml 以此名稱把 {@code app.log.dir} 放進 context */
    private static final String CONFIGURED_PROPERTY = "APP_LOG_DIR";

    @Override
    public String getPropertyValue() {
        String configured = getContext().getProperty(CONFIGURED_PROPERTY);
        String directory = configured == null || configured.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "smart-ticket-logs").toString()
                : configured;
        return directory.replace('\\', '/');
    }
}
