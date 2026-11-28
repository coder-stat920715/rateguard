package com.rateguard.common.policy;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.Scope;

/**
 * Wire contract between rate-limit-config-service and the gateways.
 *
 * @param tenant null = applies to every tenant
 * @param plan   null = applies to every plan (BASIC / PREMIUM / ENTERPRISE)
 * @param api    null = all APIs; otherwise the API name (orders, payments, ...). For scope SERVICE: the microservice name
 */
public record PolicyDto(
        long id,
        String tenant,
        Scope scope,
        String plan,
        String api,
        Algorithm algorithm,
        long capacity,
        double refillPerSecond,
        long windowSeconds,
        boolean enabled,
        long version) {

    /** Validates the numbers (throws IllegalArgumentException for an invalid policy). */
    public RateLimitRule toRule() {
        return new RateLimitRule(scope, algorithm, capacity, refillPerSecond, windowSeconds, version);
    }
}
