package com.smartticket.aiassist.jev;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 測試用的本機假 Jev（JDK 內建 HttpServer）：不連外、不需要金鑰。記下收到的每個請求，
 * 可設定回應狀態與內容，也可「卡住不回應」模擬逾時（卡到 {@link #release()} 或 {@link #close()}，不靠固定睡眠）。
 */
public final class FakeJevServer implements AutoCloseable {

    /** 收到的一個請求。 */
    public record Received(String method, String authorization, String contentType, String body) {
    }

    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "fake-jev");
        thread.setDaemon(true);
        return thread;
    });
    private final HttpServer server;
    private final AtomicInteger redirectTargetCount = new AtomicInteger();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private volatile CountDownLatch releaseBlocked = new CountDownLatch(1);
    private volatile int status = 200;
    private volatile String responseBody = "{}";
    private volatile boolean blocking;
    private volatile boolean redirect;

    private FakeJevServer(HttpServer server) {
        this.server = server;
    }

    public static FakeJevServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            FakeJevServer fake = new FakeJevServer(server);
            server.setExecutor(fake.executor);
            server.createContext("/v1/systemone", fake::handle);
            server.createContext("/elsewhere", exchange -> {
                fake.redirectTargetCount.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
            return fake;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        // 先讀完請求再記錄，requestCount 增加時 body 一定已就緒
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new Received(exchange.getRequestMethod(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Content-Type"), body));
        if (blocking) {
            try {
                releaseBlocked.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            if (redirect) {
                exchange.getResponseHeaders().add("Location", baseUrl() + "/elsewhere");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException ex) {
            // 用戶端已逾時離開（連線被關閉），忽略
            exchange.close();
        }
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** 完整的呼叫位址（對應 ai.jev.url）。 */
    public String url() {
        return baseUrl() + "/v1/systemone";
    }

    /** 之後的請求以此狀態與內容回應。 */
    public void respond(int status, String body) {
        this.status = status;
        this.responseBody = body;
    }

    /** 之後的請求收到後不回應，直到 {@link #release()} 或 {@link #close()}。 */
    public void blockRequests() {
        this.blocking = true;
    }

    /** 之後的請求回 302 導向本機的另一個位址（用來證明不跟隨 redirect）。 */
    public void redirectRequests() {
        this.redirect = true;
    }

    /** 放行卡住的請求，並回復為正常回應；每個測試開始前呼叫以還原狀態。 */
    public void release() {
        releaseBlocked.countDown();
        blocking = false;
        releaseBlocked = new CountDownLatch(1);
    }

    /** 清除記錄並回復為預設（200、空物件、不卡住、不導向）。 */
    public void reset() {
        release();
        redirect = false;
        status = 200;
        responseBody = "{}";
        received.clear();
        redirectTargetCount.set(0);
    }

    public List<Received> requests() {
        return List.copyOf(received);
    }

    public int requestCount() {
        return received.size();
    }

    public int redirectTargetCount() {
        return redirectTargetCount.get();
    }

    /**
     * 等到至少收到 count 個請求（有上限），條件成立即返回。用在逾時情境：
     * 用戶端放棄時伺服器可能還沒處理完該請求，先等它到達再斷言數量。
     */
    public boolean awaitRequests(int count, long maxMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMillis);
        while (received.size() < count) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() {
        releaseBlocked.countDown();
        server.stop(0);
        executor.shutdownNow();
    }
}
