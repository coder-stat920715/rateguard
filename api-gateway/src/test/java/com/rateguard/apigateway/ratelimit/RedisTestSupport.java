package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.Scope;
import java.util.UUID;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

/** One shared Redis container for all limiter tests (requires Docker). */
abstract class RedisTestSupport {

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final LettuceConnectionFactory FACTORY;
    static final RedisScriptRunner RUNNER;

    static {
        REDIS.start();
        FACTORY = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        FACTORY.afterPropertiesSet();
        RUNNER = new RedisScriptRunner(new ReactiveStringRedisTemplate(FACTORY));
    }

    /** Redis server time, the same clock the Lua scripts use. */
    static long redisNowMillis() {
        try (var connection = FACTORY.getConnection()) {
            return connection.serverCommands().time(java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    /** Blocks until (redis time % window) is within [lo, hi]. */
    static void waitForPhase(long windowMs, long lo, long hi) throws InterruptedException {
        while (true) {
            long phase = redisNowMillis() % windowMs;
            if (phase >= lo && phase <= hi) {
                return;
            }
            Thread.sleep(5);
        }
    }

    /** Unique subject per test so tests never share counters. */
    static RateLimitKey userKey(String api) {
        return new RateLimitKey("test", Scope.USER, "u-" + UUID.randomUUID(), api);
    }
}
