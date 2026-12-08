package com.smartticket.dashboard.security;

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
    public static final String USERNAME = "test-admin";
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

    /** 以指定角色簽發的 Bearer 標頭值。 */
    public static String bearer(String... roles) {
        return "Bearer " + sign(claims(roles).build());
    }

    /** 一組合法的 claims，角色由參數指定；測試可覆寫個別欄位。 */
    public static JWTClaimsSet.Builder claims(String... roles) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("aaaaaaaa-0000-4000-8000-000000000002")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("typ", "Bearer")
                .claim("preferred_username", USERNAME)
                .claim("realm_access", Map.of("roles", List.of(roles)));
    }

    public static String sign(JWTClaimsSet claims) {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(TRUSTED_KEY.getKeyID()).build(), claims);
        try {
            jwt.sign(new RSASSASigner(TRUSTED_KEY));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return jwt.serialize();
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
