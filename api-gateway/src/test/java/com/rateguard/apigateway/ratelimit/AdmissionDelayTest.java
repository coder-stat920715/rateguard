package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.RateLimitDecision;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

class AdmissionDelayTest {

    @Test
    void holdsAnAllowedRequestForTheAssignedDelayWithoutBlocking() {
        var decision = RateLimitDecision.allowedAfterDelay(10, 5, 1, 300);
        StepVerifier.withVirtualTime(() -> AdmissionDelay.awaitTurn(decision))
                .expectSubscription()
                .expectNoEvent(Duration.ofMillis(299))
                .thenAwait(Duration.ofMillis(1))
                .verifyComplete();
    }

    @Test
    void doesNotDelayImmediateOrRejectedDecisions() {
        StepVerifier.create(AdmissionDelay.awaitTurn(RateLimitDecision.allowed(10, 5, 1))).verifyComplete();
        StepVerifier.create(AdmissionDelay.awaitTurn(RateLimitDecision.rejected(10, 1, 1))).verifyComplete();
    }
}
