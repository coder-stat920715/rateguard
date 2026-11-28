package com.rateguard.apigateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.apigateway.policy.PolicyCache;
import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import java.util.List;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;

/**
 * Redis is frozen mid-flight. Orders must keep flowing (fail open, flagged degraded); payments must be refused with a
 * 503 (fail closed); after Redis thaws the limiter must recover on its own. Needs Docker; has its own Redis container.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(GatewayTestSupport.TestJwtConfig.class)
@Disabled
class RateLimitOutageIntegrationTest {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final MockWebServer BACKEND;

    static {
        REDIS.start();
        BACKEND = GatewayTestSupport.backend();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String base = "http://localhost:" + BACKEND.getPort();
        r.add("rateguard.gateway.order-service-uri", () -> base);
        r.add("rateguard.gateway.payment-service-uri", () -> base);
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("rateguard.kafka.enabled", () -> "false");
        r.add("rateguard.policy.loader.enabled", () -> "false");
        r.add("rateguard.ratelimit.circuit-breaker.window-size", () -> "4");
        r.add("rateguard.ratelimit.circuit-breaker.minimum-calls", () -> "2");
        r.add("rateguard.ratelimit.circuit-breaker.open-duration", () -> "1s");
    }

    @AfterAll
    static void stop() throws Exception {
        thaw();
        BACKEND.shutdown();
    }

    static void freeze() {
        REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
    }

    static void thaw() {
        try {
            REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
        } catch (RuntimeException notPaused) {
            // nothing to undo
        }
    }

    @Autowired PolicyCache cache;
    @Autowired WebTestClient client;

    @Test
    void ordersFailOpenPaymentsFailClosedThenRecover() throws Exception {
        cache.replace(new PolicySnapshotDto(5000, List.of(
                new PolicyDto(1, null, Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 1000, 1000, 0, true, 1))));
        String token = GatewayTestSupport.token("u1", "outage-tenant", "BASIC", List.of("USER"));

        client.get().uri("/api/orders").header("Authorization", "Bearer " + token).exchange()
                .expectStatus().isOk().expectHeader().doesNotExist("X-RateLimit-Status");

        freeze();
        try {
            client.get().uri("/api/orders").header("Authorization", "Bearer " + token).exchange()
                    .expectStatus().isOk().expectHeader().valueEquals("X-RateLimit-Status", "degraded");
            client.post().uri("/api/payments").header("Authorization", "Bearer " + token).exchange()
                    .expectStatus().isEqualTo(503).expectHeader().exists("Retry-After")
                    .expectBody().jsonPath("$.status").isEqualTo(503);
        } finally {
            thaw();
        }

        long deadline = System.currentTimeMillis() + 20_000;
        boolean recovered = false;
        while (System.currentTimeMillis() < deadline && !recovered) {
            var result = client.post().uri("/api/payments").header("Authorization", "Bearer " + token).exchange().returnResult(String.class);
            recovered = result.getStatus().value() == 200 && result.getResponseHeaders().getFirst("X-RateLimit-Status") == null;
            if (!recovered) {
                Thread.sleep(300);
            }
        }
        assertThat(recovered).as("limiter recovered by itself after Redis thawed").isTrue();
    }
}
