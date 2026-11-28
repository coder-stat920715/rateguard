package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitRule;

final class Validation {

    private Validation() {
    }

    static void check(RateLimitRule rule, Algorithm expected, int permits, long max) {
        if (rule.algorithm() != expected) {
            throw new IllegalArgumentException("Rule is for " + rule.algorithm() + " but limiter handles " + expected);
        }
        if (permits < 1 || permits > max) {
            throw new IllegalArgumentException("permits must be between 1 and " + max + " but was " + permits);
        }
    }
}
