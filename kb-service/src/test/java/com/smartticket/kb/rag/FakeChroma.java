package com.smartticket.kb.rag;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 測試用的假 Chroma 伺服器（JDK 內建 com.sun.net.httpserver），模擬 v2 REST 的最小行為，
 * 並記錄每次請求。不需要真實的 Chroma。
 */
final class FakeChroma implements AutoCloseable {

    static final String COLLECTION_ID = "11111111-2222-4333-8444-555555555555";
    static final String COLLECTION_PATH = "/api/v2/tenants/default_tenant/databases/default_database/collections/smart_ticket_kb";

    record Request(String method, String path, String body) {
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile boolean collectionExists;
    /** 不為 0 時，所有請求都回此狀態碼 */
    private volatile int failWithStatus;
    private volatile String queryResponse = "{\"ids\":[[]],\"documents\":[[]],\"metadatas\":[[]],\"distances\":[[]]}";
    private volatile String getResponse = "{\"ids\":[]}";

    FakeChroma() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    void collectionExists(boolean exists) {
        this.collectionExists = exists;
    }

    void failWithStatus(int status) {
        this.failWithStatus = status;
    }

    void queryResponse(String json) {
        this.queryResponse = json;
    }

    void getResponse(String json) {
        this.getResponse = json;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        requests.add(new Request(method, path, body));

        int status = 200;
        String response = "{}";
        if (failWithStatus != 0) {
            status = failWithStatus;
            response = "{\"error\":\"InternalError\",\"message\":\"simulated\"}";
        } else if (path.equals(COLLECTION_PATH) && method.equals("GET")) {
            if (collectionExists) {
                response = "{\"id\":\"" + COLLECTION_ID + "\",\"name\":\"smart_ticket_kb\"}";
            } else {
                status = 404;
                response = "{\"error\":\"NotFoundError\",\"message\":\"Collection [smart_ticket_kb] does not exist\"}";
            }
        } else if (path.endsWith("/collections") && method.equals("POST")) {
            collectionExists = true;
            response = "{\"id\":\"" + COLLECTION_ID + "\",\"name\":\"smart_ticket_kb\"}";
        } else if (path.endsWith("/query")) {
            response = queryResponse;
        } else if (path.endsWith("/get")) {
            response = getResponse;
        }

        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
