package com.rateguard.common.ratelimit;

/**
 * What to do when the limiter itself cannot decide (Redis down, slow, saturated, circuit open).
 * FAIL_OPEN: let traffic through (availability first). FAIL_CLOSED: reject (safety first).
 * Either way the outcome is flagged as degraded, counted and logged: rate limiting is never silently disabled.
 */
public enum FailureMode {
    FAIL_OPEN,
    FAIL_CLOSED
}
