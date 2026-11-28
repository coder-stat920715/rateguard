package com.rateguard.apigateway.ratelimit;

/** Bounded set of reasons the limiter could not decide; safe to use as a metric tag. */
public enum RedisFailureCause {
    TIMEOUT, CONNECTION, CIRCUIT_OPEN, BULKHEAD_FULL, SCRIPT_ERROR, UNKNOWN;

    public String tag() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
