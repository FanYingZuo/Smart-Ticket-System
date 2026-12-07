package com.smartticket.ticket.triage;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** 本機假的 Keycloak token 端點與 ai-assist-service 分類端點（JDK 內建 HttpServer）。 */
public final class FakeServices implements AutoCloseable {

    public record Call(String path, String authorization, String requestId, String body) {
    }

    public final List<Call> tokenCalls = new CopyOnWriteArrayList<>();
    public final List<Call> triageCalls = new CopyOnWriteArrayList<>();

    public volatile int tokenStatus;
    public volatile long tokenDelayMillis;
    public volatile long tokenExpiresIn;
    public volatile int triageStatus;
    public volatile String triageBody;
    public volatile long triageDelayMillis;
    /** 先送出 header，內容延後這麼久才送 */
    public volatile long triageBodyDelayMillis;

    private final HttpServer server;

    public FakeServices() {
        reset();
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/token", exchange -> {
            tokenCalls.add(record(exchange));
            sleep(tokenDelayMillis);
            String body = tokenStatus == 200
                    ? "{\"access_token\":\"fake-token-" + tokenCalls.size() + "\",\"token_type\":\"Bearer\","
                    + "\"expires_in\":" + tokenExpiresIn + "}"
                    : "{\"error\":\"unauthorized_client\"}";
            respond(exchange, tokenStatus, body, 0);
        });
        server.createContext("/internal/triage", exchange -> {
            triageCalls.add(record(exchange));
            sleep(triageDelayMillis);
            respond(exchange, triageStatus, triageBody, triageBodyDelayMillis);
        });
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable);
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
    }

    public void reset() {
        tokenCalls.clear();
        triageCalls.clear();
        tokenStatus = 200;
        tokenDelayMillis = 0;
        tokenExpiresIn = 300;
        triageStatus = 200;
        triageBody = result("NETWORK", "P1", "network");
        triageDelayMillis = 0;
        triageBodyDelayMillis = 0;
    }

    public static String result(String category, String priority, String team) {
        return "{\"category\":\"" + category + "\",\"priority\":\"" + priority + "\",\"suggestedTeam\":\"" + team
                + "\",\"estimatedHours\":2.5}";
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public String tokenUri() {
        return url() + "/token";
    }

    /** 沒有任何程式在聽的位址。 */
    public static String unreachableUrl() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return "http://127.0.0.1:" + socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private static Call record(HttpExchange exchange) throws IOException {
        return new Call(exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("X-Request-Id"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static void respond(HttpExchange exchange, int status, String body, long bodyDelayMillis)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        // 長度 0 在 HttpServer 代表 chunked，沒有內容時要傳 -1
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            sleep(bodyDelayMillis);
            out.write(bytes);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
