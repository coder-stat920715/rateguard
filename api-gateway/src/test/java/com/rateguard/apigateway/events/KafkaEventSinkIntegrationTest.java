package com.rateguard.apigateway.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import com.rateguard.common.event.Topics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

@Disabled
class KafkaEventSinkIntegrationTest {

    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    static {
        KAFKA.start();
    }

    @Test
    void publishedEventsArriveOnTheTrafficTopicAsJson() throws Exception {
        var factory = new DefaultKafkaProducerFactory<String, String>(Map.of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "value.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "max.block.ms", 3000));
        var sink = new KafkaEventSink(new KafkaTemplate<>(factory), new ObjectMapper(), new SimpleMeterRegistry(), 100);
        sink.start();
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", "it-" + System.nanoTime(),
                "auto.offset.reset", "earliest",
                "key.deserializer", "org.apache.kafka.common.serialization.StringDeserializer",
                "value.deserializer", "org.apache.kafka.common.serialization.StringDeserializer"))) {
            consumer.subscribe(List.of(Topics.TRAFFIC));
            sink.publish(RateGuardEvent.builder(EventType.RATE_LIMIT_EXCEEDED, "gw-test").tenant("acme").subject("abc123").api("orders").count(42).build());
            ConsumerRecord<String, String> received = null;
            long deadline = System.currentTimeMillis() + 20_000;
            while (received == null && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    received = r;
                }
            }
            assertThat(received).as("event consumed from Kafka").isNotNull();
            JsonNode json = new ObjectMapper().readTree(received.value());
            assertThat(json.get("type").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
            assertThat(json.get("count").asLong()).isEqualTo(42);
            assertThat(received.key()).isEqualTo("acme:orders");
        } finally {
            sink.stop();
        }
    }
}
