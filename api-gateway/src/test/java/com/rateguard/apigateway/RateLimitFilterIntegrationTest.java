package com.rateguard.apigateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.apigateway.policy.PolicyCache;
import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.containers.GenericContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Full stack: Spring Cloud Gateway + JWT + filter + real Redis + fake backend. Requires Docker. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(GatewayTestSupport.TestJwtConfig.class)
@Disabled
class RateLimitFilterIntegrationTest {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final MockWebServer BACKEND;
    static final AtomicLong VERSION = new AtomicLong(1000);

    static {
        REDIS.start();
        BACKEND = GatewayTestSupport.backend();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String base = "http://localhost:" + BACKEND.getPort();
        r.add("rateguard.gateway.user-service-uri", () -> base);
        r.add("rateguard.gateway.order-service-uri", () -> base);
        r.add("rateguard.gateway.payment-service-uri", () -> base);
        r.add("rateguard.gateway.config-service-uri", () -> base);
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("rateguard.kafka.enabled", () -> "false");
        r.add("rateguard.policy.loader.enabled", () -> "false");
    }

    @AfterAll
    static void stop() throws Exception {
        BACKEND.shutdown();
    }

    @Autowired PolicyCache cache;
    @Autowired WebTestClient client;
    @LocalServerPort int port;

    void policies(PolicyDto... p) {
        cache.replace(new PolicySnapshotDto(VERSION.incrementAndGet(), List.of(p)));
    }

    static PolicyDto policy(Scope scope, String plan, String api, Algorithm a, long cap, double refill, long window) {
        return new PolicyDto(VERSION.incrementAndGet(), null, scope, plan, api, a, cap, refill, window, true, 1);
    }

    static String tenant() {
        return "t" + System.nanoTime();
    }

    WebTestClient.ResponseSpec get(String path, String token) {
        return client.get().uri(path).header("Authorization", "Bearer " + token).exchange();
    }

    @Test
    void quotaIsEnforcedWith429JsonAndRateLimitHeaders() {
        policies(policy(Scope.USER, "PREMIUM", null, Algorithm.TOKEN_BUCKET, 3, 0.001, 0));
        String token = GatewayTestSupport.token("u1", tenant(), "PREMIUM", List.of("USER"));
        for (int remaining = 2; remaining >= 0; remaining--) {
            get("/api/orders", token).expectStatus().isOk()
                    .expectHeader().valueEquals("X-RateLimit-Limit", "3")
                    .expectHeader().valueEquals("X-RateLimit-Remaining", String.valueOf(remaining))
                    .expectHeader().exists("X-RateLimit-Reset").expectHeader().exists("RateLimit-Reset");
        }
        get("/api/orders", token).expectStatus().isEqualTo(429)
                .expectHeader().exists("Retry-After").expectHeader().valueEquals("X-RateLimit-Remaining", "0")
                .expectHeader().valueEquals("RateLimit-Limit", "3").expectHeader().exists("X-Correlation-Id")
                .expectBody()
                .jsonPath("$.status").isEqualTo(429).jsonPath("$.error").isEqualTo("Too Many Requests")
                .jsonPath("$.message").isEqualTo("API rate limit exceeded").jsonPath("$.path").isEqualTo("/api/orders")
                .jsonPath("$.retryAfterSeconds").isNumber().jsonPath("$.timestamp").isNotEmpty();
    }

    @Test
    void usersDoNotConsumeEachOthersQuota() {
        policies(policy(Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 2, 0.001, 0));
        String t = tenant();
        String a = GatewayTestSupport.token("alice", t, "BASIC", List.of("USER"));
        String b = GatewayTestSupport.token("bob", t, "BASIC", List.of("USER"));
        get("/api/orders", a).expectStatus().isOk();
        get("/api/orders", a).expectStatus().isOk();
        get("/api/orders", a).expectStatus().isEqualTo(429);
        get("/api/orders", b).expectStatus().isOk();
    }

    @Test
    void paymentsAreProtectedMoreStrictlyThanOrders() {
        policies(policy(Scope.USER, null, "payments", Algorithm.SLIDING_WINDOW_LOG, 2, 0, 3600),
                policy(Scope.USER, null, "orders", Algorithm.TOKEN_BUCKET, 100, 100, 0));
        String token = GatewayTestSupport.token("u1", tenant(), "BASIC", List.of("USER"));
        get("/api/payments", token).expectStatus().isOk();
        get("/api/payments", token).expectStatus().isOk();
        get("/api/payments", token).expectStatus().isEqualTo(429);
        get("/api/orders", token).expectStatus().isOk();
    }

    @Test
    void globalLimitIsSharedAcrossUsers() {
        policies(policy(Scope.GLOBAL, null, null, Algorithm.FIXED_WINDOW, 5, 0, 3600),
                policy(Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 100, 100, 0));
        String t = tenant();   // GLOBAL counter is per tenant namespace in the key, so this test owns its counter
        for (int i = 0; i < 5; i++) {
            get("/api/orders", GatewayTestSupport.token("user" + i, t, "BASIC", List.of("USER"))).expectStatus().isOk();
        }
        get("/api/orders", GatewayTestSupport.token("another", t, "BASIC", List.of("USER"))).expectStatus().isEqualTo(429)
                .expectHeader().valueEquals("RateLimit-Limit", "5");
    }

    @Test
    void anonymousAuthEndpointsAreLimitedPerIp() {
        policies(policy(Scope.IP, null, "auth", Algorithm.SLIDING_WINDOW_COUNTER, 2, 0, 3600));
        client.post().uri("/auth/login").exchange().expectStatus().isOk();
        client.post().uri("/auth/login").exchange().expectStatus().isOk();
        client.post().uri("/auth/login").exchange().expectStatus().isEqualTo(429);
    }

    @Test
    void thousandConcurrentRequestsFromOneUserNeverExceedTheQuota() {
        policies(policy(Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 100, 0.001, 0));
        String token = GatewayTestSupport.token("burst-user", tenant(), "BASIC", List.of("USER"));
        WebClient http = WebClient.create("http://localhost:" + port);
        Map<Integer, Long> byStatus = Flux.range(0, 1000)
                .flatMap(i -> http.get().uri("/api/orders").header("Authorization", "Bearer " + token)
                        .exchangeToMono(r -> r.releaseBody().thenReturn(r.statusCode().value())), 64)
                .collectList().block().stream()
                .collect(java.util.stream.Collectors.groupingBy(s -> s, java.util.stream.Collectors.counting()));
        assertThat(byStatus.get(200)).as("allowed").isEqualTo(100L);
        assertThat(byStatus.get(429)).as("rejected").isEqualTo(900L);
    }

    @Test
    void queueingLeakyBucketSmoothsABurstAndRejectsWhenTheQueueIsFull() {
        policies(policy(Scope.USER, null, null, Algorithm.LEAKY_BUCKET_QUEUE, 5, 10, 0));   // one release every 100 ms, 5 may wait
        String token = GatewayTestSupport.token("shaped", tenant(), "BASIC", List.of("USER"));
        WebClient http = WebClient.create("http://localhost:" + port);
        long start = System.nanoTime();
        List<long[]> results = Flux.range(0, 8)
                .flatMap(i -> http.get().uri("/api/orders").header("Authorization", "Bearer " + token)
                        .exchangeToMono(r -> r.releaseBody().thenReturn(new long[] {r.statusCode().value(), (System.nanoTime() - start) / 1_000_000})))
                .collectList().block();
        long ok = results.stream().filter(r -> r[0] == 200).count();
        long limited = results.stream().filter(r -> r[0] == 429).count();
        assertThat(ok).isBetween(5L, 6L);
        assertThat(limited).isBetween(2L, 3L);
        assertThat(results.stream().filter(r -> r[0] == 200).mapToLong(r -> r[1]).max().orElse(0))
                .as("the last admitted request was held back by the queue").isGreaterThanOrEqualTo(300);
    }
}
