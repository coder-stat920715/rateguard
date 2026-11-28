package com.rateguard.monitoring;

import com.rateguard.common.event.RateGuardEvent;

public interface AlertPublisher {
    void publish(RateGuardEvent alert);
}
