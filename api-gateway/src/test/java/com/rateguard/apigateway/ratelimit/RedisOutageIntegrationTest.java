package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.apigateway.config.RedisClientOptions;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.FailureMode;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.Scope;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

/**
 * Real outage: the Redis container is FROZEN (docker pause) so connections hang, then thawed. Uses its own container
 * so other tests are unaffected.
 */
@Disabled
class RedisOutageIntegrationTest {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static LettuceConnectionFactory factory;
    static GuardedRateLimiter guard;

    static {
        REDIS.start();
        var client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofMillis(200))
                .clientOptions(RedisClientOptions.create(Duration.ofMillis(500)))
                .build();
        factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)), client);
        factory.afterPropertiesSet();
        var combined = new CombinedRateLimiter(new RedisScriptRunner(new ReactiveStringRedisTemplate(factory)));
        var props = new RateLimitProperties(FailureMode.FAIL_OPEN, Map.of("payments", FailureMode.FAIL_CLOSED),
                Duration.ofMillis(150), 64, 1, new RateLimitProperties.CircuitBreakerSettings(4, 4, 50, Duration.ofMillis(500), 1));
        guard = new GuardedRateLimiter(combined, props, new SimpleMeterRegistry());
    }

    @AfterAll
    static void cleanUp() {
        unfreeze();
    }

    static void freeze() {
        REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
    }

    static void unfreeze() {
        try {
            REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
        } catch (RuntimeException alreadyRunning) {
            // not paused: nothing to do
        }
    }

    static GuardedDecision check(String api) throws Exception {
        var key = new RateLimitKey("test", Scope.USER, "u-outage", api);
        var rule = new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 1_000_000, 0, 3600, 1);
        return guard.check(api, List.of(new PolicyCheck(key, rule, 1))).toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void redisOutageDegradesPerApiPolicyThenRecovers() throws Exception {
        assertThat(check("orders").degraded()).isFalse();

        freeze();
        try {
            for (int i = 0; i < 5; i++) {
                GuardedDecision orders = check("orders");
                assertThat(orders.degraded()).isTrue();
                assertThat(orders.allowed()).as("orders fail open").isTrue();
                GuardedDecision payments = check("payments");
                assertThat(payments.degraded()).isTrue();
                assertThat(payments.allowed()).as("payments fail closed").isFalse();
            }
            assertThat(check("orders").cause()).as("breaker is open by now").isEqualTo(RedisFailureCause.CIRCUIT_OPEN);
        } finally {
            unfreeze();
        }

        // Recovery: after the open duration the breaker probes Redis again and closes.
        long deadline = System.currentTimeMillis() + 15_000;
        GuardedDecision last = null;
        while (System.currentTimeMillis() < deadline) {
            last = check("orders");
            if (!last.degraded()) {
                break;
            }
            Thread.sleep(250);
        }
        assertThat(last).isNotNull();
        assertThat(last.degraded()).as("limiter recovered after Redis came back").isFalse();
    }
}
