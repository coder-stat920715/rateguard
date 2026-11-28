package com.rateguard.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrafficEventConsumerTest {

    final ObjectMapper mapper = new ObjectMapper();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final StatsService stats = new StatsService(Clock.systemUTC(), 240);
    final List<RateGuardEvent> alerts = new ArrayList<>();
    final AbuseDetector detector = new AbuseDetector(alerts::add, new AlertStore(), Clock.systemUTC(), 5, 10, 10, 3, 60);
    final TrafficEventConsumer consumer = new TrafficEventConsumer(mapper, stats, detector, meters);

    @Test
    void validEventsFeedTheStatsAndTheDetector() throws Exception {
        consumer.handle(mapper.writeValueAsString(RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw").api("orders").plan("basic").allowed(7).build()));
        consumer.handle(mapper.writeValueAsString(RateGuardEvent.builder(EventType.RATE_LIMIT_EXCEEDED, "gw").subject("u1").count(50).build()));
        assertThat(stats.summary(5).allowed()).isEqualTo(7);
        assertThat(alerts).hasSize(1);
        assertThat(meters.get("rateguard.monitoring.events").tag("type", "traffic_summary").counter().count()).isEqualTo(1.0);
    }

    @Test
    void poisonMessagesAreSkippedNotFatal() {
        consumer.handle("{not json");
        consumer.handle("{\"eventId\":\"x\"}");   // no type
        assertThat(meters.get("rateguard.monitoring.events.invalid").counter().count()).isEqualTo(2.0);
    }
}
