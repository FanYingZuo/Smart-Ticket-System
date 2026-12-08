package com.smartticket.kb.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * 驗證 embedding 呼叫的連線與讀取逾時設定有生效（architecture.md 5.1）。
 * 全程只連本機假伺服器，不連 OpenAI，也不需要金鑰。
 */
class EmbeddingHttpConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(EmbeddingHttpConfig.class);

    @Test
    void defaultsInMainConfigFileAreFiveAndTwentySeconds() throws IOException {
        // 直接讀正式設定檔，確認 application.yml 的值就是 5 秒與 20 秒
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("config/application.yml", new ClassPathResource("config/application.yml"));

        runner.withInitializer(context -> sources.forEach(
                        source -> context.getEnvironment().getPropertySources().addLast(source)))
                .run(context -> {
                    EmbeddingHttpProperties properties = context.getBean(EmbeddingHttpProperties.class);
                    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(20));
                });
    }

    @Test
    void recordFallsBackToFiveAndTwentySecondsWhenUnset() {
        runner.run(context -> {
            EmbeddingHttpProperties properties = context.getBean(EmbeddingHttpProperties.class);
            assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(20));
        });
    }

    @Test
    void readTimeoutFromPropertiesIsAppliedToRestClientBuilder() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow", exchange -> {
            try {
                // 回應延遲超過讀取逾時（300ms）
                Thread.sleep(2_000);
                exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            runner.withPropertyValues("kb.embedding-http.read-timeout=300ms")
                    .run(context -> {
                        RestClientCustomizer customizer = context.getBean(RestClientCustomizer.class);
                        RestClient.Builder builder = RestClient.builder();
                        customizer.customize(builder);
                        RestClient client = builder.baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                                .build();

                        assertThatThrownBy(() -> client.get().uri("/slow").retrieve().toBodilessEntity())
                                .isInstanceOf(ResourceAccessException.class)
                                .hasCauseInstanceOf(SocketTimeoutException.class);
                    });
        } finally {
            server.stop(0);
        }
    }
}
