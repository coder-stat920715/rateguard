package com.rateguard.common.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class RateLimitDecisionTest {

    @Test
    void rejectedAlwaysAsksForAtLeastOneSecondAndHasNoDelay() {
        RateLimitDecision d = RateLimitDecision.rejected(10, 5, 0);
        assertThat(d.allowed()).isFalse();
        assertThat(d.retryAfterSeconds()).isEqualTo(1);
        assertThat(d.delayMillis()).isZero();
    }

    @Test
    void delayedDecisionCarriesTheDelay() {
        RateLimitDecision d = RateLimitDecision.allowedAfterDelay(10, 4, 2, 350);
        assertThat(d.allowed()).isTrue();
        assertThat(d.delayMillis()).isEqualTo(350);
        assertThat(RateLimitDecision.allowed(10, 4, 2).delayMillis()).isZero();
    }

    @Test
    void negativeDelayIsRejected() {
        assertThatThrownBy(() -> new RateLimitDecision(true, 1, 1, 1, 0, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void leakyBucketQueueRuleNeedsALeakRate() {
        assertThatThrownBy(() -> new RateLimitRule(Scope.USER, Algorithm.LEAKY_BUCKET_QUEUE, 10, 0, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(RedisKeyBuilder.build(new RateLimitKey("t", Scope.USER, "u", "orders"), Algorithm.LEAKY_BUCKET_QUEUE))
                .isEqualTo("rg:{t:user:u}:orders:lbq");
    }
}
