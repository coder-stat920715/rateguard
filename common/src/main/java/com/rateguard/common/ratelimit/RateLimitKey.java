package com.rateguard.common.ratelimit;

import java.util.Objects;

/**
 * Identifies one counter: who (scope + id), within which tenant, against which API.
 *
 * @param api logical API name (e.g. "orders", "payments") or "all"
 */
public record RateLimitKey(String tenant, Scope scope, String subjectId, String api) {

    public RateLimitKey {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(subjectId, "subjectId");
        Objects.requireNonNull(api, "api");
    }
}
