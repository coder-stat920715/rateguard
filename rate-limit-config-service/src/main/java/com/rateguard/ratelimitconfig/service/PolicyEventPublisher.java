package com.rateguard.ratelimitconfig.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import com.rateguard.common.event.Topics;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Announces policy changes AFTER the transaction commits (so gateways never react to a change that was rolled back).
 * A failure here is only logged: gateways poll the version as a safety net.
 */
@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class PolicyEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(PolicyEventPublisher.class);
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;

    public PolicyEventPublisher(KafkaTemplate<String, String> kafka, ObjectMapper mapper) {
        this.kafka = kafka;
        this.mapper = mapper;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onChange(PolicyChangedEvent change) {
        try {
            RateGuardEvent event = RateGuardEvent.builder(EventType.POLICY_UPDATED, "rate-limit-config-service")
                    .count(change.version())
                    .details(Map.of("action", change.action(), "policyId", String.valueOf(change.policyId()), "admin", change.admin()))
                    .build();
            kafka.send(Topics.POLICY_UPDATES, "policies", mapper.writeValueAsString(event));
        } catch (Exception e) {
            log.warn("Could not announce policy version {} on Kafka (gateways will pick it up by polling): {}", change.version(), e.toString());
        }
    }
}
