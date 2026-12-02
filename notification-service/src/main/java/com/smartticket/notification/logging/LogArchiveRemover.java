package com.smartticket.notification.logging;

import ch.qos.logback.core.rolling.helper.ArchiveRemover;
import ch.qos.logback.core.spi.ContextAwareBase;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 清除已輪替的舊 log 檔：超過保留天數者刪除；其餘由新到舊累計大小，超出上限的最舊檔案刪除。
 *
 * <p>不使用 Logback 內建的清理器：它只往回檢查有限的期數，服務停機較久後，
 * 更舊的檔案不會被刪除，也不計入大小上限。本類別每次掃描目錄內全部的已輪替檔。
 * 只處理檔名符合 {@code <名稱>.<yyyy-MM-dd>.<序號>.log} 的檔案。
 */
class LogArchiveRemover extends ContextAwareBase implements ArchiveRemover {

    private final Path directory;
    private final Pattern archiveName;
    private int maxHistory;
    private long totalSizeCap;

    LogArchiveRemover(Path directory, String baseName) {
        this.directory = directory;
        this.archiveName = Pattern.compile(Pattern.quote(baseName) + "\\.(\\d{4}-\\d{2}-\\d{2})\\.(\\d{1,9})\\.log");
    }

    @Override
    public void setMaxHistory(int maxHistory) {
        this.maxHistory = maxHistory;
    }

    /** @param totalSizeCap 已輪替檔的大小上限（不含使用中的檔案） */
    @Override
    public void setTotalSizeCap(long totalSizeCap) {
        this.totalSizeCap = totalSizeCap;
    }

    @Override
    public Future<?> cleanAsynchronously(Instant now) {
        return getContext().getAlternateExecutorService().submit(() -> cleanSafely(now));
    }

    /**
     * 背景工作用的清理入口。掃描目錄途中的錯誤以 {@code DirectoryIteratorException} 等執行期例外拋出；
     * 不接住的話，定時排程之後就不會再執行。
     */
    void cleanSafely(Instant now) {
        try {
            clean(now);
        } catch (RuntimeException ex) {
            addWarn("清理舊 log 檔失敗 " + directory, ex);
        }
    }

    @Override
    public synchronized void clean(Instant now) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        LocalDate oldestKept = LocalDate.ofInstant(now, ZoneId.systemDefault()).minusDays(maxHistory);
        List<Archive> kept = new ArrayList<>();
        for (Archive archive : archives()) {
            if (archive.date().isBefore(oldestKept)) {
                delete(archive.path());
            } else {
                kept.add(archive);
            }
        }
        Comparator<Archive> byAge = Comparator.comparing(Archive::date).thenComparingInt(Archive::index);
        kept.sort(byAge.reversed());
        long total = 0;
        for (Archive archive : kept) {
            // 一旦超過上限，這個與更舊的檔案全部刪除，保留下來的紀錄在時間上才是連續的
            total += archive.size();
            if (total > totalSizeCap) {
                delete(archive.path());
            }
        }
    }

    private List<Archive> archives() {
        List<Archive> result = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path path : files) {
                Matcher matcher = archiveName.matcher(path.getFileName().toString());
                if (matcher.matches() && Files.isRegularFile(path)) {
                    try {
                        result.add(new Archive(path, LocalDate.parse(matcher.group(1)),
                                Integer.parseInt(matcher.group(2)), Files.size(path)));
                    } catch (DateTimeParseException ex) {
                        addWarn("略過日期不合法的 log 檔 " + path);
                    }
                }
            }
        } catch (IOException ex) {
            addWarn("無法讀取 log 目錄 " + directory, ex);
        }
        return result;
    }

    private void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            addWarn("無法刪除舊 log 檔 " + path, ex);
        }
    }

    private record Archive(Path path, LocalDate date, int index, long size) {
    }
}
