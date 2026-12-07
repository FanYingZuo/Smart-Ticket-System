package com.smartticket.ticket.triage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 建單時呼叫 ai-assist-service 分類的設定（architecture.md 4.1、5.1）。
 *
 * @param enabled      總開關；false 時不呼叫，直接採用請求的值
 * @param url          ai-assist-service 位址
 * @param timeout      分類呼叫的整體逾時
 * @param tokenTimeout 取 Token 的連線與讀取逾時
 * @param tokenUri     Keycloak token 端點；不做 issuer 探索，啟動時不連 Keycloak
 * @param clientSecret client {@code ticket-service} 的 secret，只從環境變數讀取
 */
@ConfigurationProperties(prefix = "ticket.triage")
public record TriageProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("http://localhost:8084") String url,
        @DefaultValue("10s") Duration timeout,
        @DefaultValue("3s") Duration tokenTimeout,
        @DefaultValue("http://localhost:8080/realms/smart-ticket/protocol/openid-connect/token") String tokenUri,
        @DefaultValue("") String clientSecret) {

    /** 不含 client secret，避免被印進 log。 */
    @Override
    public String toString() {
        return "TriageProperties[enabled=" + enabled + ", timeout=" + timeout + ", tokenTimeout=" + tokenTimeout + "]";
    }
}
