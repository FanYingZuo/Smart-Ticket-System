package com.smartticket.kb.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/** 向量庫與 Chroma 用戶端的組裝（architecture.md 5.1）。建立物件時都不連線，連線延後到第一次使用。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KbProperties.class)
class RagConfig {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

    @Bean
    ChromaClient chromaClient(KbProperties properties, ObjectMapper objectMapper) {
        RestClient restClient = chromaRestClient(properties.getChroma().getUrl());
        return new ChromaClient(restClient, properties.getChroma().getTenant(),
                properties.getChroma().getDatabase(), objectMapper);
    }

    /** Chroma 用的 RestClient，連線與讀取都有逾時（連線 5 秒、讀取 30 秒），避免無回應時永久等待。 */
    static RestClient chromaRestClient(String baseUrl) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    KbVectorStore kbVectorStore(ChromaClient chromaClient, EmbeddingModel embeddingModel,
                                ObjectMapper objectMapper) {
        return new KbVectorStore(chromaClient, embeddingModel, objectMapper);
    }
}
