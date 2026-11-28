package com.rateguard.apigateway.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/** Kafka is unreachable (nothing listens on port 1). Publishing must stay instant and never throw. */
@Disabled
class KafkaEventSinkOutageTest {

    @Test
    void publishingNeverBlocksOrFailsWhileKafkaIsDown() {
        var factory = new DefaultKafkaProducerFactory<String, String>(Map.of(
                "bootstrap.servers", "localhost:1",
                "key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "value.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "max.block.ms", 300, "delivery.timeout.ms", 1000, "request.timeout.ms", 500, "linger.ms", 0));
        var meters = new SimpleMeterRegistry();
        var sink = new KafkaEventSink(new KafkaTemplate<>(factory), new ObjectMapper(), meters, 10);
        sink.start();
        try {
            long start = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                sink.publish(RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw").api("orders").build());
            }
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertThat(millis).as("1000 publishes while Kafka is down").isLessThan(500);
            assertThat(meters.get("rateguard.events.dropped").counter().count()).as("bounded queue drops instead of growing").isGreaterThan(900);
        } finally {
            sink.stop();
        }
    }
}
