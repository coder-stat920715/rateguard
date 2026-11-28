package com.rateguard.apigateway.events;

import com.rateguard.common.event.RateGuardEvent;

/** Fire-and-forget. Implementations must never block or throw on the request path. */
public interface EventSink {
    void publish(RateGuardEvent event);
}
