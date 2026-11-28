package com.rateguard.apigateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewaySecurityRoutingTest {

    static final String ISSUER = "rateguard-user-service";
    static final RSAKey KEY = generate();
    static final RSAKey OTHER_KEY = generate();
    static final MockWebServer BACKEND = new MockWebServer();
    static final int DEAD_PORT = freePort();

    static {
        BACKEND.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setHeader("Content-Type", "application/json").setBody("{\"ok\":true}");
            }
        });
        try {
            BACKEND.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class TestJwt {
        @Bean
        @Primary
        ReactiveJwtDecoder testDecoder() throws Exception {
            NimbusReactiveJwtDecoder d = NimbusReactiveJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
            d.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
            return d;
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String base = "http://localhost:" + BACKEND.getPort();
        r.add("rateguard.gateway.user-service-uri", () -> base);
        r.add("rateguard.gateway.order-service-uri", () -> base);
        r.add("rateguard.gateway.config-service-uri", () -> base);
        r.add("rateguard.gateway.payment-service-uri", () -> "http://localhost:" + DEAD_PORT);
        r.add("rateguard.ratelimit.enabled", () -> "false");      // this test is about security/routing only
        r.add("rateguard.kafka.enabled", () -> "false");
        r.add("rateguard.policy.loader.enabled", () -> "false");
    }

    @Autowired WebTestClient client;

    @BeforeEach
    void drain() throws InterruptedException {
        while (BACKEND.takeRequest(20, TimeUnit.MILLISECONDS) != null) {
            // discard requests left by earlier tests
        }
    }

    @AfterAll
    static void stop() throws IOException {
        BACKEND.shutdown();
    }

    // ---------- helpers ----------
    static RSAKey generate() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String token(RSAKey signer, String sub, String plan, List<String> roles, String issuer, Instant exp) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder().subject(sub).issuer(issuer).jwtID(UUID.randomUUID().toString())
                    .issueTime(Date.from(Instant.now().minusSeconds(5))).expirationTime(Date.from(exp))
                    .claim("tenant", "acme").claim("plan", plan).claim("roles", roles).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signer.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(signer));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String userToken(String sub) {
        return token(KEY, sub, "PREMIUM", List.of("USER"), ISSUER, Instant.now().plusSeconds(300));
    }

    static String adminToken() {
        return token(KEY, "admin-1", "ENTERPRISE", List.of("ADMIN"), ISSUER, Instant.now().plusSeconds(300));
    }

    // ---------- authentication ----------
    @Test
    void protectedRouteWithoutTokenIs401AndNeverReachesBackend() throws Exception {
        client.get().uri("/api/orders").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().exists("X-Correlation-Id")
                .expectBody().jsonPath("$.status").isEqualTo(401).jsonPath("$.path").isEqualTo("/api/orders");
        assertThat(BACKEND.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void spoofedUserHeaderWithoutTokenIsStillRejected() throws Exception {
        client.get().uri("/api/orders").header("X-User-Id", "admin").exchange().expectStatus().isUnauthorized();
        assertThat(BACKEND.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void tamperedExpiredForeignKeyAndWrongIssuerTokensAreRejected() throws Exception {
        String good = userToken("u1");
        String[] p = good.split("\\.");
        String tampered = p[0] + "." + p[1].substring(0, p[1].length() - 2) + (p[1].endsWith("AA") ? "BB" : "AA") + "." + p[2];
        String expired = token(KEY, "u1", "BASIC", List.of("USER"), ISSUER, Instant.now().minusSeconds(3600));
        String foreign = token(OTHER_KEY, "u1", "BASIC", List.of("USER"), ISSUER, Instant.now().plusSeconds(300));
        String wrongIssuer = token(KEY, "u1", "BASIC", List.of("USER"), "evil-issuer", Instant.now().plusSeconds(300));
        for (String bad : List.of(tampered, expired, foreign, wrongIssuer, "not.a.jwt")) {
            client.get().uri("/api/orders").header("Authorization", "Bearer " + bad).exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody().jsonPath("$.message").isEqualTo("Invalid or expired token");
        }
        assertThat(BACKEND.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
    }

    // ---------- identity propagation ----------
    @Test
    void validTokenIsRoutedAndIdentityComesFromJwtNotFromClientHeaders() throws Exception {
        String token = userToken("u1");
        client.get().uri("/api/orders/42").header("Authorization", "Bearer " + token)
                .header("X-User-Id", "admin").header("X-User-Plan", "ENTERPRISE").header("X-Tenant-Id", "other")
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.ok").isEqualTo(true);
        RecordedRequest seen = BACKEND.takeRequest(2, TimeUnit.SECONDS);
        assertThat(seen).isNotNull();
        assertThat(seen.getPath()).isEqualTo("/api/orders/42");
        assertThat(seen.getHeaders().values("X-User-Id")).containsExactly("u1");
        assertThat(seen.getHeaders().values("X-User-Plan")).containsExactly("PREMIUM");
        assertThat(seen.getHeaders().values("X-Tenant-Id")).containsExactly("acme");
        assertThat(seen.getHeader("X-User-Roles")).isEqualTo("USER");
        assertThat(seen.getHeader("Authorization")).isEqualTo("Bearer " + token);
    }

    @Test
    void spoofedIdentityHeadersAreStrippedOnPublicRoutes() throws Exception {
        client.post().uri("/auth/login").header("X-User-Id", "admin").header("X-User-Roles", "ADMIN")
                .exchange().expectStatus().isOk();
        RecordedRequest seen = BACKEND.takeRequest(2, TimeUnit.SECONDS);
        assertThat(seen).isNotNull();
        assertThat(seen.getHeader("X-User-Id")).isNull();
        assertThat(seen.getHeader("X-User-Roles")).isNull();
    }

    // ---------- authorization ----------
    @Test
    void adminRoutesRequireAdminRole() throws Exception {
        client.get().uri("/admin/rate-limits").header("Authorization", "Bearer " + userToken("u1"))
                .exchange().expectStatus().isForbidden().expectBody().jsonPath("$.status").isEqualTo(403);
        assertThat(BACKEND.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
        client.get().uri("/admin/rate-limits").header("Authorization", "Bearer " + adminToken())
                .exchange().expectStatus().isOk();
    }

    // ---------- correlation ids ----------
    @Test
    void validCorrelationIdIsEchoedAndUnsafeOneIsReplaced() {
        client.get().uri("/api/orders").header("X-Correlation-Id", "abc-12345678").header("Authorization", "Bearer " + userToken("u1"))
                .exchange().expectHeader().valueEquals("X-Correlation-Id", "abc-12345678");
        client.get().uri("/api/orders").header("X-Correlation-Id", "bad id\twith spaces").exchange()
                .expectHeader().value("X-Correlation-Id", v -> assertThat(v).matches("[0-9a-f-]{36}"));
    }

    // ---------- failure handling ----------
    @Test
    void downstreamUnavailableGives503Json() {
        client.post().uri("/api/payments").header("Authorization", "Bearer " + userToken("u1"))
                .exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.message").isEqualTo("Downstream service unavailable");
    }

    @Test
    void unknownPathWhenAuthenticatedIs404Json() {
        client.get().uri("/nope").header("Authorization", "Bearer " + userToken("u1"))
                .exchange().expectStatus().isNotFound().expectBody().jsonPath("$.message").isEqualTo("No route found");
    }

    @Test
    void jwksAndActuatorInternalsAreNotRoutable() {
        client.get().uri("/.well-known/jwks.json").exchange().expectStatus().isUnauthorized();
        client.get().uri("/actuator/env").exchange().expectStatus().isUnauthorized();
    }
}
