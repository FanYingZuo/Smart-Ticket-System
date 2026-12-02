package com.smartticket.notification.logging;

import ch.qos.logback.core.rolling.RollingFileAppender;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 在 {@link RollingFileAppender} 上加兩件事（architecture.md 4.2）：
 *
 * <ul>
 * <li>log 檔無法寫入（目錄建不出來或沒有權限）時不啟動本 appender，服務照常啟動、只輸出到 console。
 *     直接交給 Logback 處理會產生 ERROR 狀態，Spring Boot 會因此中止啟動。</li>
 * <li>使用中的檔案超過保留天數沒有新紀錄時不會輪替，因此每小時檢查一次並清除。</li>
 * </ul>
 */
public class LogFileAppender<E> extends RollingFileAppender<E> {

    private ScheduledFuture<?> expiryTask;

    @Override
    public void start() {
        try {
            Path file = Path.of(rawFileProperty()).toAbsolutePath();
            Files.createDirectories(file.getParent());
            if (!Files.isWritable(file.getParent())) {
                throw new IOException("目錄不可寫入");
            }
            Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND).close();
        } catch (IOException | RuntimeException ex) {
            String message = "無法寫入 log 檔 " + rawFileProperty() + "（" + ex.getClass().getSimpleName()
                    + "），本檔停用，紀錄只輸出到 console";
            addWarn(message);
            System.err.println("WARN " + message);
            return;
        }
        super.start();

        if (isStarted() && getRollingPolicy() instanceof CappedRollingPolicy<?>) {
            expiryTask = getContext().getScheduledExecutorService()
                    .scheduleAtFixedRate(() -> dropExpiredActiveFile(Instant.now()), 1, 1, TimeUnit.HOURS);
            getContext().addScheduledFuture(expiryTask);
        }
    }

    @Override
    public void stop() {
        if (expiryTask != null) {
            expiryTask.cancel(false);
            expiryTask = null;
        }
        super.stop();
    }

    /**
     * 使用中的檔案超過保留天數沒有寫入時（檔內紀錄全部過期），清除後重新開檔。
     * 寫入與輪替都持有 {@code streamWriteLock}，關檔、刪除、重開全程持有同一把鎖，不會與它們交錯。
     * 例外一律接住：排程工作丟出例外後就不會再執行。
     */
    void dropExpiredActiveFile(Instant now) {
        try {
            streamWriteLock.lock();
            try {
                if (!isStarted() || !(getRollingPolicy() instanceof CappedRollingPolicy<?> policy)) {
                    return;
                }
                Path file = Path.of(getFile());
                // 取得鎖之後才判斷：等鎖期間可能剛寫入新紀錄
                if (!policy.isExpired(file, now)) {
                    return;
                }
                closeOutputStream();
                try {
                    Files.delete(file);
                    policy.resetActiveLength();
                } finally {
                    // 刪除失敗也要重新開檔，之後的紀錄才寫得進去
                    openFile(getFile());
                }
            } finally {
                streamWriteLock.unlock();
            }
        } catch (IOException | RuntimeException ex) {
            addWarn("無法清除過期的 log 檔 " + getFile(), ex);
        }
    }
}
