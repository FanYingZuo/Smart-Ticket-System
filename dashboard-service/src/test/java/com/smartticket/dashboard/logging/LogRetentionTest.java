package com.smartticket.dashboard.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.util.FileSize;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** log 檔的保留天數與大小上限（architecture.md 4.2）。使用獨立的 LoggerContext 與小額度。 */
class LogRetentionTest {

    private static final long KB = 1024;
    /** 每筆紀錄約 500 位元組 */
    private static final String PADDING = "x".repeat(480);

    @TempDir
    private Path directory;

    private final LoggerContext context = new LoggerContext();
    private LogFileAppender<ILoggingEvent> appender;

    @AfterEach
    void stop() {
        close();
        context.stop();
    }

    @Test
    void totalSizeIncludingActiveFile_staysWithinCapAndDropsOldestFirst() {
        Logger logger = open(30, "100KB");

        for (int i = 0; i < 600; i++) {
            logger.info("record-{}; {}", i, PADDING);
        }
        close();

        // 單檔在超過上限後才輪替，最多多出一筆紀錄
        assertThat(files()).allSatisfy(file -> assertThat(size(file)).isLessThanOrEqualTo(10 * KB + KB));
        assertThat(files().stream().mapToLong(this::size).sum()).isBetween(80 * KB, 100 * KB + KB);
        String all = String.join("", files().stream().map(this::read).toList());
        assertThat(all).contains("record-599;", "record-500;").doesNotContain("record-0;", "record-100;");
    }

    @Test
    void restart_countsExistingActiveFileTowardSegmentSize() {
        for (int run = 0; run < 5; run++) {
            Logger logger = open(30, "100KB");
            for (int i = 0; i < 12; i++) {
                logger.info("run-{}-{} {}", run, i, PADDING);
            }
            close();
        }

        assertThat(files()).hasSizeGreaterThan(1)
                .allSatisfy(file -> assertThat(size(file)).isLessThanOrEqualTo(10 * KB + KB));
        // 已輪替的檔案必須寫滿才輪替；既有長度若被重複計算，會提早輪替出較小的檔案
        assertThat(files()).filteredOn(file -> !file.getFileName().toString().equals("general.log"))
                .isNotEmpty()
                .allSatisfy(file -> assertThat(size(file)).isGreaterThanOrEqualTo(10 * KB));
    }

    @Test
    void cleanup_onlyTouchesItsOwnArchives() throws IOException {
        String old = LocalDate.now().minusDays(400).toString();
        Path own = Files.writeString(directory.resolve("general." + old + ".0.log"), "own");
        Path otherTier = Files.writeString(directory.resolve("important." + old + ".0.log"), "keep");
        Path similarName = Files.writeString(directory.resolve("mygeneral." + old + ".0.log"), "keep");
        Path nested = Files.writeString(
                Files.createDirectory(directory.resolve("sub")).resolve("general." + old + ".0.log"), "keep");

        open(30, "100KB");
        close();

        assertThat(own).doesNotExist();
        assertThat(otherTier).exists();
        assertThat(similarName).exists();
        assertThat(nested).exists();
    }

    /** 服務持續執行、該層長期沒有新紀錄時，使用中的檔案也要過期。 */
    @Test
    void runningAppender_dropsActiveFileOnlyAfterRetention_andKeepsWriting() {
        Logger logger = open(30, "100KB");
        Path active = directory.resolve("general.log");
        logger.info("old-record");

        appender.dropExpiredActiveFile(Instant.now().plus(Duration.ofDays(30)));
        assertThat(read(active)).contains("old-record");

        appender.dropExpiredActiveFile(Instant.now().plus(Duration.ofDays(31)));
        assertThat(read(active)).isEmpty();

        logger.info("new-record");
        assertThat(read(active)).contains("new-record").doesNotContain("old-record");
        assertNoProblems();
    }

    @Test
    void afterActiveFileExpires_nextDaysRolloverStillWorks() {
        Logger logger = open(30, "100KB");
        logger.info("old-record");
        Instant later = Instant.now().plus(Duration.ofDays(31));

        appender.dropExpiredActiveFile(later);
        // 讓輪替判斷看到 31 天後的時間，下一筆紀錄會先觸發跨日輪替
        policy().getTimeBasedFileNamingAndTriggeringPolicy().setCurrentTime(later.toEpochMilli());
        logger.info("first-after-gap");
        logger.info("second-after-gap");
        assertNoProblems();
        // 輪替會在背景清理舊檔，等它完成再讀檔
        close();

        assertThat(read(directory.resolve("general.log"))).contains("first-after-gap", "second-after-gap");
        assertThat(files().stream().map(this::read)).noneMatch(text -> text.contains("old-record"));
    }

    /** 清除過期的使用中檔案後，單檔大小重新起算。 */
    @Test
    void afterActiveFileExpires_segmentSizeRestartsFromZero() {
        Logger logger = open(30, "100KB");
        for (int i = 0; i < 15; i++) {
            logger.info("before-{} {}", i, PADDING);
        }
        appender.dropExpiredActiveFile(Instant.now().plus(Duration.ofDays(31)));

        for (int i = 0; i < 15; i++) {
            logger.info("after-{} {}", i, PADDING);
        }

        assertThat(files()).containsExactly(directory.resolve("general.log"));
        assertNoProblems();
    }

    @Test
    void expiryRunningWhileOtherThreadWrites_doesNotBreakAppender() throws InterruptedException {
        Logger logger = open(30, "100KB");
        Thread writer = new Thread(() -> {
            for (int i = 0; i < 500; i++) {
                logger.info("concurrent-{} {}", i, PADDING);
            }
        });
        writer.start();
        while (writer.isAlive()) {
            appender.dropExpiredActiveFile(Instant.now().plus(Duration.ofDays(31)));
        }
        writer.join();
        logger.info("last-record");

        assertThat(read(directory.resolve("general.log"))).contains("last-record");
        assertNoProblems();
    }

    @Test
    void backgroundCleanup_swallowsRuntimeExceptions() {
        LogArchiveRemover failing = new LogArchiveRemover(directory, "general") {
            @Override
            public void clean(Instant now) {
                throw new DirectoryIteratorException(new IOException("模擬掃描目錄途中失敗"));
            }
        };
        context.start();
        failing.setContext(context);

        assertThatCode(() -> failing.cleanSafely(Instant.now())).doesNotThrowAnyException();
        assertThat(context.getStatusManager().getCopyOfStatusList())
                .anyMatch(status -> status.getLevel() == Status.WARN
                        && status.getMessage().startsWith("清理舊 log 檔失敗"));
    }

    private CappedRollingPolicy<ILoggingEvent> policy() {
        return (CappedRollingPolicy<ILoggingEvent>) appender.getRollingPolicy();
    }

    /** Logback 把寫檔問題記在內部狀態而不拋出例外。 */
    private void assertNoProblems() {
        assertThat(context.getStatusManager().getCopyOfStatusList())
                .filteredOn(status -> status.getLevel() == Status.ERROR
                        || (status.getLevel() == Status.WARN
                        && !status.getMessage().contains("SizeAndTimeBasedRollingPolicy")))
                .isEmpty();
    }

    @Test
    void startup_deletesArchivesOlderThanRetention_evenAfterLongDowntime() throws IOException {
        Path boundary = archive(30, 0);
        Path expired = archive(31, 0);
        // Logback 內建的啟動清理不會回溯到這麼久以前
        Path longExpired = archive(400, 0);
        Path unrelated = Files.writeString(directory.resolve("notes.txt"), "keep");

        open(30, "100KB");
        close();

        assertThat(boundary).exists();
        assertThat(unrelated).exists();
        assertThat(expired).doesNotExist();
        assertThat(longExpired).doesNotExist();
    }

    @Test
    void startup_dropsActiveFileNotWrittenWithinRetention() throws IOException {
        Path active = Files.writeString(directory.resolve("general.log"), "old-record\n");
        Files.setLastModifiedTime(active, FileTime.from(Instant.now().minus(Duration.ofDays(32))));

        open(30, "100KB").info("new-record");
        close();

        assertThat(files().stream().map(this::read)).noneMatch(text -> text.contains("old-record"));
        assertThat(read(active)).contains("new-record");
    }

    @Test
    void loweredCap_isAppliedOnStartupByDateThenNumericIndex() throws IOException {
        Path older = archive(2, 0, 4 * KB);
        Path index2 = archive(1, 2, 4 * KB);
        Path index10 = archive(1, 10, 4 * KB);

        // 上限 10KB：舊檔額度 9KB，只容得下最新的兩個
        open(30, "10KB");
        close();

        assertThat(index10).exists();
        assertThat(index2).exists();
        assertThat(older).doesNotExist();
    }

    private Logger open(int maxHistory, String maxSize) {
        if (context.getMDCAdapter() == null) {
            context.setMDCAdapter(new LogbackMDCAdapter());
        }
        context.start();
        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern("%msg%n");
        encoder.start();

        String base = directory.toString().replace('\\', '/');
        appender = new LogFileAppender<>();
        appender.setContext(context);
        appender.setName("FILE");
        appender.setEncoder(encoder);
        appender.setFile(base + "/general.log");

        CappedRollingPolicy<ILoggingEvent> policy = new CappedRollingPolicy<>();
        policy.setContext(context);
        policy.setParent(appender);
        policy.setFileNamePattern(base + "/general.%d{yyyy-MM-dd}.%i.log");
        policy.setMaxHistory(maxHistory);
        policy.setMaxSize(FileSize.valueOf(maxSize));
        appender.setRollingPolicy(policy);
        policy.start();
        appender.start();
        assertThat(appender.isStarted()).isTrue();

        Logger logger = context.getLogger("retention-test");
        logger.setLevel(Level.INFO);
        logger.addAppender(appender);
        return logger;
    }

    /** 停止 appender 會等待背景的清理工作完成。 */
    private void close() {
        if (appender != null) {
            context.getLogger("retention-test").detachAppender(appender);
            appender.stop();
            appender = null;
        }
    }

    private Path archive(int daysAgo, int index) throws IOException {
        return archive(daysAgo, index, 10);
    }

    private Path archive(int daysAgo, int index, long bytes) throws IOException {
        Path file = directory.resolve("general." + LocalDate.now().minusDays(daysAgo) + "." + index + ".log");
        return Files.write(file, "a".repeat((int) bytes).getBytes(StandardCharsets.US_ASCII));
    }

    private List<Path> files() {
        try (Stream<Path> paths = Files.list(directory)) {
            return paths.toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private long size(Path file) {
        return file.toFile().length();
    }

    private String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
