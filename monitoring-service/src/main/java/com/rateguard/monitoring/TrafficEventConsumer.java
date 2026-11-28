package com.rateguard.monitoring;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import com.rateguard.common.event.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** A malformed message is logged and skipped: one poison message must never block the topic. */
@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class TrafficEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(TrafficEventConsumer.class);
    private final ObjectMapper mapper;
    private final StatsService stats;
    private final AbuseDetector detector;
    private final MeterRegistry meters;

    public TrafficEventConsumer(ObjectMapper mapper, StatsService stats, AbuseDetector detector, MeterRegistry meters) {
        this.mapper = mapper;
        this.stats = stats;
        this.detector = detector;
        this.meters = meters;
    }

    @KafkaListener(topics = Topics.TRAFFIC, groupId = "monitoring-service")
    public void onTraffic(String payload) {
        handle(payload);
    }

    void handle(String payload) {
        try {
            RateGuardEvent event = mapper.readValue(payload, RateGuardEvent.class);
            if (event.type() == null) {
                throw new IllegalArgumentException("event without type");
            }
            stats.record(event);
            if (event.type() == EventType.RATE_LIMIT_EXCEEDED) {
                detector.onExceeded(event);
            }
            meters.counter("rateguard.monitoring.events", "type", event.type().name().toLowerCase(java.util.Locale.ROOT)).increment();
        } catch (Exception e) {
            meters.counter("rateguard.monitoring.events.invalid").increment();
            log.warn("Skipping unreadable event: {}", e.toString());
        }
    }
}
