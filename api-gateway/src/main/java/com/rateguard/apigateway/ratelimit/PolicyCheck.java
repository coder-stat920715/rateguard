package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;

/** One policy a request must satisfy (e.g. "per-user payments", "global"). */
public record PolicyCheck(RateLimitKey key, RateLimitRule rule, int permits) {
}
