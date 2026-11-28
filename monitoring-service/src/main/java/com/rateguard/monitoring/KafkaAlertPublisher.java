package com.rateguard.monitoring;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.RateGuardEvent;
import com.rateguard.common.event.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaAlertPublisher implements AlertPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaAlertPublisher.class);
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;

    public KafkaAlertPublisher(KafkaTemplate<String, String> kafka, ObjectMapper mapper) {
        this.kafka = kafka;
        this.mapper = mapper;
    }

    @Override
    public void publish(RateGuardEvent alert) {
        try {
            kafka.send(Topics.ALERTS, alert.subject(), mapper.writeValueAsString(alert));
        } catch (Exception e) {
            log.warn("Could not publish alert to Kafka (it is still visible via the API): {}", e.toString());
        }
    }
}
