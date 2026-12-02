package com.smartticket.notification.logging;

import ch.qos.logback.core.rolling.SizeAndTimeBasedFileNamingAndTriggeringPolicy;
import ch.qos.logback.core.rolling.TimeBasedRollingPolicy;
import ch.qos.logback.core.rolling.helper.ArchiveRemover;
import ch.qos.logback.core.util.FileSize;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 依日期與大小輪替，並限制保留天數與「含使用中檔案」的總大小（architecture.md 4.2）。
 *
 * <p>設定項：{@code fileNamePattern}（含 {@code %d{yyyy-MM-dd}} 與 {@code %i}）、
 * {@code maxHistory}（保留天數）、{@code maxSize}（總大小上限）。
 * 單檔大小取上限的十分之一、最多 10MB；其餘額度給已輪替的舊檔。
 * 清理時機：啟動時、每次輪替時，以及之後每小時一次。
 */
public class CappedRollingPolicy<E> extends TimeBasedRollingPolicy<E> {

    private static final long MAX_SEGMENT_SIZE = 10 * 1024 * 1024;
    private static final long MIN_TOTAL_SIZE = 10 * 1024;
    private static final String SUFFIX = ".log";

    private FileSize maxSize;
    private long segmentSize;
    private long archiveSizeCap;
    private SegmentTriggeringPolicy<E> triggering;

    public void setMaxSize(FileSize maxSize) {
        this.maxSize = maxSize;
    }

    public FileSize getMaxSize() {
        return maxSize;
    }

    /** 單一檔案的大小上限；start() 之後才有值。 */
    public long getSegmentSize() {
        return segmentSize;
    }

    /** 已輪替舊檔的總大小上限（不含使用中的檔案）；start() 之後才有值。 */
    public long getArchiveSizeCap() {
        return archiveSizeCap;
    }

    @Override
    public void start() {
        if (maxSize == null || maxSize.getSize() < MIN_TOTAL_SIZE || getMaxHistory() <= 0) {
            addError("maxSize 至少 10KB，maxHistory 必須為正整數");
            return;
        }
        segmentSize = Math.min(MAX_SEGMENT_SIZE, maxSize.getSize() / 10);
        archiveSizeCap = maxSize.getSize() - segmentSize;

        Path activeFile = Path.of(getParentsRawFileProperty()).toAbsolutePath();
        String fileName = activeFile.getFileName().toString();
        String baseName = fileName.endsWith(SUFFIX)
                ? fileName.substring(0, fileName.length() - SUFFIX.length()) : fileName;
        LogArchiveRemover remover = new LogArchiveRemover(activeFile.getParent(), baseName);
        // 長期沒有新紀錄後重啟：此時尚未開檔，直接刪除過期的使用中檔案
        deleteIfExpired(activeFile);

        triggering = new SegmentTriggeringPolicy<>(activeFile, remover);
        triggering.setMaxFileSize(new FileSize(segmentSize));
        setTimeBasedFileNamingAndTriggeringPolicy(triggering);
        setTotalSizeCap(new FileSize(archiveSizeCap));
        setCleanHistoryOnStart(true);
        super.start();

        if (isStarted()) {
            // 沒有新紀錄時不會輪替，另外定時清理過期的舊檔
            ScheduledFuture<?> task = getContext().getScheduledExecutorService()
                    .scheduleAtFixedRate(() -> remover.cleanSafely(Instant.now()), 1, 1, TimeUnit.HOURS);
            getContext().addScheduledFuture(task);
        }
    }

    /** 使用中的檔案是否有內容，且最後一次寫入已超過保留天數（檔內紀錄全部過期）。 */
    boolean isExpired(Path activeFile, Instant now) throws IOException {
        if (!Files.isRegularFile(activeFile) || Files.size(activeFile) == 0) {
            return false;
        }
        ZoneId zone = ZoneId.systemDefault();
        LocalDate lastWrite = LocalDate.ofInstant(Files.getLastModifiedTime(activeFile).toInstant(), zone);
        return lastWrite.isBefore(LocalDate.ofInstant(now, zone).minusDays(getMaxHistory()));
    }

    /** 使用中的檔案被清除後，單檔大小重新起算。呼叫端須持有 appender 的寫入鎖。 */
    void resetActiveLength() {
        triggering.lengthCounter.reset();
    }

    private void deleteIfExpired(Path activeFile) {
        try {
            if (isExpired(activeFile, Instant.now())) {
                Files.delete(activeFile);
            }
        } catch (IOException ex) {
            addWarn("無法清除過期的 log 檔 " + activeFile, ex);
        }
    }

    private static final class SegmentTriggeringPolicy<E> extends SizeAndTimeBasedFileNamingAndTriggeringPolicy<E> {

        private final Path activeFile;
        private final LogArchiveRemover remover;

        SegmentTriggeringPolicy(Path activeFile, LogArchiveRemover remover) {
            this.activeFile = activeFile;
            this.remover = remover;
        }

        /**
         * 父類別會以 WARN 建議改用 SizeAndTimeBasedRollingPolicy（能略過提示的建構子未公開），
         * Spring Boot 啟動時會把 WARN 狀態印出來。這裡需要子類別化才能換掉清理器，因此降為 INFO。
         */
        @Override
        public void addWarn(String message) {
            if (message.contains("SizeAndTimeBasedRollingPolicy")) {
                addInfo(message);
            } else {
                super.addWarn(message);
            }
        }

        @Override
        public void start() {
            super.start();
            // 本版 Logback 重啟後從 0 起算大小，需補上既有檔案的長度，否則使用中的檔案會超過單檔上限
            lengthCounter.add(activeFile.toFile().length());
        }

        @Override
        protected ArchiveRemover createArchiveRemover() {
            return remover;
        }
    }
}
