package com.smartticket.aiassist.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * 測試用的 Token：以執行時產生的金鑰簽章，並在本機提供對應的 JWKS，
 * 讓正式的 JwtDecoder 照常運作，不需要執行中的 Keycloak。
 */
public final class TestTokens {

    public static final String ISSUER = "http://keycloak.test/realms/smart-ticket";
    public static final String USERNAME = "test-engineer";
    /** 預設 Token 的 sub；工單的 requester_id 設為此值時，預設 Token 即為開單人 */
    public static final String SUBJECT = "aaaaaaaa-0000-4000-8000-000000000001";
    /** 預設 Token 的 engineer_id；工單的 assignee_id 設為此值時，預設 Token 即為負責工程師 */
    public static final long ENGINEER_ID = 1L;
    private static final String KEY_ID = "test-key";

    /** JWKS 公布的金鑰 */
    private static final RSAKey TRUSTED_KEY = generateKey();
    private static final String JWKS_URI = startJwksServer();

    private TestTokens() {
    }

    /** 供 {@code @DynamicPropertySource} 使用。 */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> JWKS_URI);
    }

    public static String valid() {
        return sign(claims().build());
    }

    public static String bearer() {
        return "Bearer " + valid();
    }

    /** 一組合法的 claims（ENGINEER），測試可覆寫個別欄位（設為 null 即移除）。 */
    public static JWTClaimsSet.Builder claims() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(SUBJECT)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("typ", "Bearer")
                .claim("preferred_username", USERNAME)
                .claim("realm_access", Map.of("roles", List.of("ENGINEER")))
                .claim("engineer_id", ENGINEER_ID);
    }

    public static String sign(JWTClaimsSet claims) {
        return sign(claims, TRUSTED_KEY);
    }

    public static String sign(JWTClaimsSet claims, RSAKey key) {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        try {
            jwt.sign(new RSASSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return jwt.serialize();
    }

    /** 沒有公布的金鑰，但 kid 與受信任的金鑰相同，用來產生簽章錯誤的 Token。 */
    public static RSAKey untrustedKey() {
        return generateKey();
    }

    private static RSAKey generateKey() {
        try {
            return new RSAKeyGenerator(2048).keyID(KEY_ID).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String startJwksServer() {
        byte[] body = new JWKSet(TRUSTED_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        try {
            HttpServer server = HttpServer.create(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/certs", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            String host = server.getAddress().getAddress() instanceof java.net.Inet6Address ? "[::1]" : "127.0.0.1";
            return "http://" + host + ":" + server.getAddress().getPort() + "/certs";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
