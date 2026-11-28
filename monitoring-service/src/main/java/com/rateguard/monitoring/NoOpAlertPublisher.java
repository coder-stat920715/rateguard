package com.rateguard.monitoring;

import com.rateguard.common.event.RateGuardEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "false")
public class NoOpAlertPublisher implements AlertPublisher {
    @Override
    public void publish(RateGuardEvent alert) {
        // Kafka disabled: alerts stay in the AlertStore only
    }
}
