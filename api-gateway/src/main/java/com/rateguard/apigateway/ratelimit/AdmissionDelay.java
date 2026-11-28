package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.RateLimitDecision;
import java.time.Duration;
import reactor.core.publisher.Mono;

/**
 * Holds a request for the delay assigned by the queueing leaky bucket. Uses a timer, not a blocked thread, so
 * thousands of waiting requests cost memory only. If the client disconnects while waiting, the reserved slot is
 * intentionally NOT refunded: the downstream rate can then only ever be lower than configured, never higher.
 */
public final class AdmissionDelay {

    private AdmissionDelay() {
    }

    public static Mono<Void> awaitTurn(RateLimitDecision decision) {
        if (!decision.allowed() || decision.delayMillis() <= 0) {
            return Mono.empty();
        }
        return Mono.delay(Duration.ofMillis(decision.delayMillis())).then();
    }
}
