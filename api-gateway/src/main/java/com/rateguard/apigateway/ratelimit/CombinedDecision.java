package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.RateLimitDecision;

/**
 * Result of evaluating several policies together.
 *
 * @param decisiveIndex index (in the submitted list) of the policy the decision describes: the rejecting policy with
 *                      the longest wait, or, when allowed, the most restrictive policy (use it for RateLimit headers)
 */
public record CombinedDecision(boolean allowed, int decisiveIndex, RateLimitDecision decision) {
}
