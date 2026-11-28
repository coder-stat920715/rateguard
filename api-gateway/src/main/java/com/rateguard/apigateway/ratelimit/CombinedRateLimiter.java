package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.RedisKeyBuilder;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import org.springframework.stereotype.Component;

/**
 * Evaluates all policies that apply to a request in ONE Redis round trip and ONE atomic script:
 * every policy is checked first and quota is consumed only if all of them pass. A request rejected by policy B
 * therefore never burns quota from policy A.
 *
 * <p>Requires all policy keys on one Redis node (standalone or Sentinel). On Redis Cluster the keys of different
 * subjects hash to different slots and Redis answers CROSSSLOT; that is surfaced as a clear error, not hidden.
 * The queueing leaky bucket returns a delay and cannot be combined: use it through
 * {@link GuardedRateLimiter#checkSingle}.
 */
@Component
public class CombinedRateLimiter {

    public static final int MAX_POLICIES = 8;

    private final RedisScriptRunner runner;

    public CombinedRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    public CompletionStage<CombinedDecision> tryAcquireAll(List<PolicyCheck> checks) {
        validate(checks);
        List<String> keys = new ArrayList<>(checks.size());
        List<String> args = new ArrayList<>(2 + checks.size() * 4);
        args.add(Integer.toString(checks.size()));
        args.add(UUID.randomUUID().toString());
        for (PolicyCheck c : checks) {
            RateLimitRule rule = c.rule();
            keys.add(RedisKeyBuilder.build(c.key(), rule.algorithm()));
            args.add(rule.algorithm().code());
            args.add(Long.toString(rule.capacity()));
            args.add(param(rule));
            args.add(Integer.toString(c.permits()));
        }
        return runner.runMulti(LuaScripts.multiPolicy(), keys, args)
                .handle((raw, error) -> {
                    if (error != null) {
                        if (mentionsCrossSlot(error)) {
                            throw new IllegalStateException("Policy keys span multiple Redis Cluster slots; combined policies "
                                    + "need standalone/Sentinel Redis or co-located keys", error);
                        }
                        throw error instanceof RuntimeException re ? re : new IllegalStateException(error);
                    }
                    return toDecision(raw, checks);
                });
    }

    private static CombinedDecision toDecision(List<Object> raw, List<PolicyCheck> checks) {
        boolean allowed = ((Number) raw.get(0)).longValue() == 1L;
        int index = ((Number) raw.get(1)).intValue();
        long remaining = ((Number) raw.get(2)).longValue();
        long retryMs = ((Number) raw.get(3)).longValue();
        long resetMs = ((Number) raw.get(4)).longValue();
        long limit = checks.get(index).rule().capacity();
        RateLimitDecision decision = allowed
                ? RateLimitDecision.allowed(limit, remaining, RedisScriptRunner.ceilSeconds(resetMs))
                : RateLimitDecision.rejected(limit, RedisScriptRunner.ceilSeconds(resetMs), RedisScriptRunner.ceilSeconds(retryMs));
        return new CombinedDecision(allowed, index, decision);
    }

    private static String param(RateLimitRule rule) {
        return switch (rule.algorithm()) {
            case TOKEN_BUCKET, LEAKY_BUCKET -> BigDecimal.valueOf(rule.refillPerSecond()).toPlainString();
            case FIXED_WINDOW, SLIDING_WINDOW_LOG, SLIDING_WINDOW_COUNTER ->
                    Long.toString(Math.multiplyExact(rule.windowSeconds(), 1000L));
            case LEAKY_BUCKET_QUEUE -> throw new IllegalArgumentException("not combinable");
        };
    }

    private static void validate(List<PolicyCheck> checks) {
        if (checks == null || checks.isEmpty()) {
            throw new IllegalArgumentException("at least one policy is required");
        }
        if (checks.size() > MAX_POLICIES) {
            throw new IllegalArgumentException("at most " + MAX_POLICIES + " policies per request");
        }
        Set<String> seen = new HashSet<>();
        for (PolicyCheck c : checks) {
            Algorithm a = c.rule().algorithm();
            if (a == Algorithm.LEAKY_BUCKET_QUEUE) {
                throw new IllegalArgumentException("LEAKY_BUCKET_QUEUE cannot be combined; use GuardedRateLimiter.checkSingle");
            }
            if (c.permits() < 1 || c.permits() > c.rule().capacity()) {
                throw new IllegalArgumentException("permits must be between 1 and " + c.rule().capacity());
            }
            if (!seen.add(RedisKeyBuilder.build(c.key(), a))) {
                throw new IllegalArgumentException("two policies resolve to the same Redis key");
            }
        }
    }

    private static boolean mentionsCrossSlot(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c.getMessage() != null && c.getMessage().contains("CROSSSLOT")) {
                return true;
            }
        }
        return false;
    }
}
