package com.rateguard.apigateway.events;

import com.rateguard.common.event.RateGuardEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "false")
public class NoOpEventSink implements EventSink {
    @Override
    public void publish(RateGuardEvent event) {
        // events disabled (tests / local runs without Kafka)
    }
}
