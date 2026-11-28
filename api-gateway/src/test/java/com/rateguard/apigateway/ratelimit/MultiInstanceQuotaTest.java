package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

/** Horizontal scaling: N gateway instances (separate connections) share one quota; adding instances never raises it. */
@Disabled
class MultiInstanceQuotaTest extends RedisTestSupport {

    private CombinedRateLimiter newGatewayInstance() {
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        return new CombinedRateLimiter(new RedisScriptRunner(new ReactiveStringRedisTemplate(factory)));
    }

    @Test
    void quotaSurvivesAGatewayRestartBecauseTheStateLivesInRedis() {
        var key = userKey("orders");
        var rule = new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 3, 0, 3600, 1);
        CombinedRateLimiter before = newGatewayInstance();
        for (int i = 0; i < 3; i++) {
            assertThat(before.tryAcquireAll(List.of(new PolicyCheck(key, rule, 1))).toCompletableFuture().join().allowed()).isTrue();
        }
        CombinedRateLimiter afterRestart = newGatewayInstance();   // a brand-new process with no memory of the old one
        assertThat(afterRestart.tryAcquireAll(List.of(new PolicyCheck(key, rule, 1))).toCompletableFuture().join().allowed())
                .as("a restart must not hand the user a fresh quota").isFalse();
    }

    @Test
    void fourGatewayInstancesTogetherAllowExactlyTheConfiguredQuota() throws Exception {
        List<CombinedRateLimiter> gateways = List.of(newGatewayInstance(), newGatewayInstance(), newGatewayInstance(), newGatewayInstance());
        var key = userKey("orders");
        var rule = new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 100, 0, 3600, 1);
        ExecutorService pool = Executors.newFixedThreadPool(64);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            CombinedRateLimiter gateway = gateways.get(i % gateways.size());
            results.add(pool.submit(() -> gateway.tryAcquireAll(List.of(new PolicyCheck(key, rule, 1)))
                    .toCompletableFuture().join().allowed()));
        }
        int allowed = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) {
                allowed++;
            }
        }
        pool.shutdown();
        assertThat(allowed).as("quota must not be multiplied by the number of instances").isEqualTo(100);
    }
}
