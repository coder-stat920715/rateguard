package com.rateguard.ratelimitconfig.web;

import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import com.rateguard.ratelimitconfig.domain.RateLimitPolicy;
import java.time.Instant;

public record PolicyResponse(long id, String tenant, Scope scope, String plan, String api, Algorithm algorithm, long capacity,
                             double refillPerSecond, long windowSeconds, boolean enabled, long version, String updatedBy, Instant updatedAt) {

    public static PolicyResponse from(RateLimitPolicy p) {
        return new PolicyResponse(p.getId(), p.getTenant(), p.getScope(), p.getPlan(), p.getApi(), p.getAlgorithm(), p.getCapacity(),
                p.getRefillPerSecond(), p.getWindowSeconds(), p.isEnabled(), p.getVersion(), p.getUpdatedBy(), p.getUpdatedAt());
    }

    public static PolicyDto toDto(RateLimitPolicy p) {
        return new PolicyDto(p.getId(), p.getTenant(), p.getScope(), p.getPlan(), p.getApi(), p.getAlgorithm(), p.getCapacity(),
                p.getRefillPerSecond(), p.getWindowSeconds(), p.isEnabled(), p.getVersion());
    }
}
