package com.smartticket.dashboard.web;

import com.smartticket.dashboard.security.TestTokens;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.boot.web.servlet.error.ErrorAttributes;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * request id 與錯誤紀錄的 header（architecture.md 4.2）：使用真實內嵌 Tomcat，Valve 才會執行。
 * 因為 MockMvc 不會執行 error dispatch，也不會經過 Valve。
 * 後半的案例限制為單一工作執行緒，讓連續請求重用同一個執行緒，才能驗證 MDC 不會殘留。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1"})
@Import({RequestIdTest.TestController.class, RequestIdTest.ProbeConfig.class})
@ExtendWith(OutputCaptureExtension.class)
class RequestIdTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final String HEADER = "X-Request-Id";
    private static final String DASHBOARD_PATH = "/api/dashboard/engineer-load";
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    /** Spring Boot 預設格式中，每筆 log 事件都以 ISO 時間開頭 */
    private static final Pattern LOG_LINE_START = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T.*");

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private MdcProbeValve probe;

    @BeforeEach
    void clearProbe() {
        probe.observations.clear();
    }

    /** 不帶 Token 的請求，用來驗證 401 回應也會回寫 request id。 */
    private HttpResponse<String> get(String requestId) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                + DASHBOARD_PATH));
        if (requestId != null) {
            request.header(HEADER, requestId);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void validIncomingRequestIdIsEchoedBackEvenOnErrorResponse() throws Exception {
        // 沒有 Token，回 401；request id 仍須回寫到 header
        HttpResponse<String> response = get("abc-123_X");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("X-Request-Id")).hasValue("abc-123_X");
    }

    @Test
    void invalidIncomingRequestIdIsReplacedByGeneratedId() throws Exception {
        HttpResponse<String> response = get("bad id with spaces!");

        String generated = response.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(generated).isNotEqualTo("bad id with spaces!");
        assertThat(UUID_TEXT.matcher(generated).matches()).isTrue();
    }

    @Test
    void missingRequestIdIsGenerated() throws Exception {
        HttpResponse<String> response = get(null);

        assertThat(response.headers().firstValue("X-Request-Id")).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "abc-123_XYZ",
            "a",
            // 邊界：64 個字元
            "0123456789012345678901234567890123456789012345678901234567890123"})
    void validIdIsReused(String id, CapturedOutput output) throws Exception {
        HttpResponse<String> response = getWithToken("/test/ok?marker=valid", id);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues(HEADER)).containsExactly(id);
        assertThat(linesContaining(output, "handling marker=valid"))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("[" + id + "]"));
    }

    @Test
    void missingIdIsGenerated(CapturedOutput output) throws Exception {
        String first = singleRequestId(getWithToken("/test/ok?marker=missing-1", null));
        String second = singleRequestId(getWithToken("/test/ok?marker=missing-2", null));

        assertThat(first).matches(VALID_ID);
        assertThat(second).matches(VALID_ID).isNotEqualTo(first);
        assertThat(linesContaining(output, "handling marker=missing-1"))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("[" + first + "]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // 65 個字元
            "01234567890123456789012345678901234567890123456789012345678901234",
            "bad id",
            "bad<script>",
            "bad.id;x=1",
            ""})
    void invalidIdIsReplacedAndNeverLogged(String invalid, CapturedOutput output) throws Exception {
        String id = singleRequestId(getWithToken("/test/ok?marker=invalid", invalid));

        assertThat(id).matches(VALID_ID).isNotEqualTo(invalid);
        assertThat(linesContaining(output, "handling marker=invalid"))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("[" + id + "]"));
        if (!invalid.isEmpty()) {
            assertThat(output.getAll()).doesNotContain(invalid);
        }
    }

    @Test
    void healthResponseCarriesId() throws Exception {
        HttpResponse<String> response = getWithToken("/actuator/health", "health-check-1");

        assertThat(response.headers().allValues(HEADER)).containsExactly("health-check-1");
    }

    @Test
    void notFoundResponseCarriesSameIdThroughErrorDispatch(CapturedOutput output) throws Exception {
        HttpResponse<String> response = getWithToken("/no-such-path", "not-found-1");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().allValues(HEADER)).containsExactly("not-found-1");
        assertThat(linesContaining(output, "building error attributes"))
                .isNotEmpty()
                .allSatisfy(line -> assertThat(line).contains("[not-found-1]"));
    }

    @Test
    void badRequestResponseCarriesId(CapturedOutput output) throws Exception {
        int start = output.getAll().length();

        // 缺少必填參數 marker
        HttpResponse<String> response = getWithToken("/test/ok", "bad-request-1");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().allValues(HEADER)).containsExactly("bad-request-1");
        String thread = awaitRequestCompletion().thread();
        assertThat(linesOnThread(awaitErrorRecord(output, start), thread))
                .anyMatch(line -> line.contains("缺少必填參數 marker"))
                .anyMatch(line -> line.contains("building error attributes"))
                .allSatisfy(line -> assertThat(line).contains("[bad-request-1]"));
    }

    /** async dispatch 會再次經過 Valve，必須沿用第一次產生的 id，不得重新產生。 */
    @Test
    void asyncDispatchKeepsGeneratedId(CapturedOutput output) throws Exception {
        int start = output.getAll().length();

        HttpResponse<String> response = getWithToken("/test/async", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("async-ok");
        String id = singleRequestId(response);
        assertThat(id).matches(VALID_ID);

        // 同一個請求會通過 Valve 兩次：初次 dispatch 與 async dispatch
        MdcObservation initial = awaitRequestCompletion();
        MdcObservation dispatch = awaitRequestCompletion();
        assertThat(List.of(initial, dispatch)).allSatisfy(observation -> {
            assertThat(observation.before()).isNull();
            assertThat(observation.after()).isNull();
        });
        assertThat(dispatch.thread()).isEqualTo(initial.thread());
        assertThat(linesOnThread(output.getAll().substring(start), initial.thread()))
                .anyMatch(line -> line.contains("starting async request"))
                .anyMatch(line -> line.contains("handling async dispatch"))
                .allSatisfy(line -> assertThat(line).contains("[" + id + "]"));
    }

    @Test
    void uncaughtExceptionLogsCarrySameId(CapturedOutput output) throws Exception {
        int start = output.getAll().length();

        HttpResponse<String> response = getWithToken("/test/boom", "boom-1");

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.headers().allValues(HEADER)).containsExactly("boom-1");
        String thread = awaitRequestCompletion().thread();
        assertAllRequestLogLinesCarry(awaitErrorRecord(output, start), thread, "boom-1");
    }

    @Test
    void generatedIdIsNotRegeneratedOnErrorDispatch(CapturedOutput output) throws Exception {
        int start = output.getAll().length();

        HttpResponse<String> response = getWithToken("/test/boom", null);

        assertThat(response.statusCode()).isEqualTo(500);
        String id = singleRequestId(response);
        assertThat(id).matches(VALID_ID);
        String thread = awaitRequestCompletion().thread();
        assertAllRequestLogLinesCarry(awaitErrorRecord(output, start), thread, id);
    }

    @Test
    void idDoesNotLeakBetweenRequestsOnSameThread(CapturedOutput output) throws Exception {
        getWithToken("/test/ok?marker=leak-1", "leak-first");
        MdcObservation first = awaitRequestCompletion();
        getWithToken("/test/boom", "leak-boom");
        MdcObservation boom = awaitRequestCompletion();
        String generated = singleRequestId(getWithToken("/test/ok?marker=leak-2", null));
        MdcObservation second = awaitRequestCompletion();

        // 確認三個請求確實在同一個執行緒上
        assertThat(List.of(boom.thread(), second.thread())).containsOnly(first.thread());
        // 進入前與離開後（含發生例外的請求）MDC 都必須是空的
        assertThat(List.of(first, boom, second)).allSatisfy(observation -> {
            assertThat(observation.before()).isNull();
            assertThat(observation.after()).isNull();
        });
        assertThat(generated).isNotIn("leak-first", "leak-boom");
        assertThat(linesContaining(output, "handling marker=leak-2"))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains("[" + generated + "]")
                        .doesNotContain("leak-first", "leak-boom"));
    }

    /** @param requestOutput 僅限發送該請求之後的輸出，排除 context 啟動等請求以外的 log */
    private static void assertAllRequestLogLinesCarry(String requestOutput, String thread, String id) {
        List<String> lines = linesOnThread(requestOutput, thread);
        // 在 filter 鏈之外寫出的錯誤紀錄必須存在且帶 id
        assertThat(lines)
                .filteredOn(line -> line.contains("ErrorLogValve"))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("ERROR [" + id + "]"));
        // error dispatch 階段的 log
        assertThat(lines).anyMatch(line -> line.contains("building error attributes"));
        assertThat(lines).allSatisfy(line -> assertThat(line).contains("[" + id + "]"));
    }

    /** 錯誤紀錄在請求通過所有 Valve 之後才寫入；回傳出現紀錄後、從 start 起的輸出。 */
    private static String awaitErrorRecord(CapturedOutput output, int start) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!output.getAll().substring(start).contains("ErrorLogValve") && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        return output.getAll().substring(start);
    }

    private static List<String> linesContaining(CapturedOutput output, String text) {
        return logLines(output.getAll()).stream()
                .filter(line -> line.contains(text))
                .toList();
    }

    /** 只取指定執行緒的 log，避免 Hikari 等背景執行緒的 log 造成偶發失敗。 */
    private static List<String> linesOnThread(String text, String thread) {
        // Spring Boot 預設格式以 [%15.15t] 輸出執行緒名稱：過長時保留末 15 字元，不足時左側補空白
        String column = thread.length() > 15
                ? thread.substring(thread.length() - 15)
                : String.format("%15s", thread);
        return logLines(text).stream()
                .filter(line -> line.contains("[" + column + "]"))
                .toList();
    }

    private static List<String> logLines(String text) {
        return text.lines()
                .filter(line -> LOG_LINE_START.matcher(line).matches())
                .toList();
    }

    /** 帶有效 Token 的請求，讓請求能到達被測的路徑（含測試用的 controller）。 */
    private HttpResponse<String> getWithToken(String path, String requestId)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", TestTokens.bearer());
        if (requestId != null) {
            builder.header(HEADER, requestId);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String singleRequestId(HttpResponse<?> response) {
        List<String> values = response.headers().allValues(HEADER);
        assertThat(values).hasSize(1);
        return values.get(0);
    }

    private MdcObservation awaitRequestCompletion() throws InterruptedException {
        MdcObservation observation = probe.observations.poll(5, TimeUnit.SECONDS);
        assertThat(observation).isNotNull();
        return observation;
    }

    record MdcObservation(String thread, String before, String after) {
    }

    /** 掛在 RequestIdValve 外層，觀察請求前後該執行緒的 MDC。 */
    static class MdcProbeValve extends ValveBase {

        final BlockingQueue<MdcObservation> observations = new LinkedBlockingQueue<>();

        MdcProbeValve() {
            super(true);
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            String before = MDC.get("requestId");
            getNext().invoke(request, response);
            observations.add(new MdcObservation(
                    Thread.currentThread().getName(), before, MDC.get("requestId")));
        }
    }

    /** 最後套用並插到 engine valve 清單最前面，確保探針位於正式 Valve 外層。 */
    record ProbeCustomizer(MdcProbeValve valve)
            implements WebServerFactoryCustomizer<TomcatServletWebServerFactory>, Ordered {

        @Override
        public void customize(TomcatServletWebServerFactory factory) {
            List<Valve> valves = new ArrayList<>(factory.getEngineValves());
            valves.add(0, valve);
            factory.setEngineValves(valves);
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfig {

        @Bean
        MdcProbeValve mdcProbeValve() {
            return new MdcProbeValve();
        }

        @Bean
        ProbeCustomizer mdcProbeCustomizer(MdcProbeValve valve) {
            return new ProbeCustomizer(valve);
        }

        /** 在 async dispatch 期間寫一筆 log，驗證該階段的 log 也帶 id。 */
        @Bean
        WebMvcConfigurer asyncDispatchLogging() {
            return new WebMvcConfigurer() {
                @Override
                public void addInterceptors(InterceptorRegistry registry) {
                    registry.addInterceptor(new HandlerInterceptor() {
                        private final Logger log = LoggerFactory.getLogger(RequestIdTest.class);

                        @Override
                        public boolean preHandle(
                                HttpServletRequest request, HttpServletResponse response, Object handler) {
                            if (request.getDispatcherType() == DispatcherType.ASYNC) {
                                log.info("handling async dispatch");
                            }
                            return true;
                        }
                    });
                }
            };
        }

        /** 在 error dispatch 期間寫一筆 log，驗證該階段的 log 也帶 id。 */
        @Bean
        ErrorAttributes loggingErrorAttributes() {
            return new DefaultErrorAttributes() {
                private final Logger log = LoggerFactory.getLogger(RequestIdTest.class);

                @Override
                public Map<String, Object> getErrorAttributes(WebRequest webRequest, ErrorAttributeOptions options) {
                    log.info("building error attributes");
                    return super.getErrorAttributes(webRequest, options);
                }
            };
        }
    }

    @RestController
    static class TestController {

        private static final Logger log = LoggerFactory.getLogger(TestController.class);

        @GetMapping("/test/ok")
        String ok(@RequestParam String marker) {
            log.info("handling marker={}", marker);
            return "ok";
        }

        @GetMapping("/test/async")
        Callable<String> async() {
            log.info("starting async request");
            return () -> "async-ok";
        }

        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("test failure");
        }
    }
}
