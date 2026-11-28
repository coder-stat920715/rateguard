package com.rateguard.apigateway.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.common.event.RateGuardEvent;
import com.rateguard.common.event.Topics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Request threads only do a non-blocking queue offer. One background thread drains the queue into Kafka, so a slow or
 * dead broker can never add latency to a request; when Kafka is down the bounded queue fills and events are DROPPED
 * and counted (rateguard.events.dropped) instead of growing memory without limit.
 */
@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaEventSink implements EventSink {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventSink.class);

    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;
    private final BlockingQueue<RateGuardEvent> queue;
    private final Counter dropped;
    private final Counter failed;
    private final Counter sent;
    private volatile boolean running = true;
    private Thread worker;
    private long lastWarn;

    public KafkaEventSink(KafkaTemplate<String, String> kafka, ObjectMapper mapper, MeterRegistry meters,
                          @Value("${rateguard.events.queue-capacity:10000}") int capacity) {
        this.kafka = kafka;
        this.mapper = mapper;
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.dropped = meters.counter("rateguard.events.dropped");
        this.failed = meters.counter("rateguard.events.failed");
        this.sent = meters.counter("rateguard.events.sent");
    }

    @PostConstruct
    void start() {
        worker = new Thread(this::drain, "rateguard-event-sender");
        worker.setDaemon(true);
        worker.start();
    }

    @PreDestroy
    void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    @Override
    public void publish(RateGuardEvent event) {
        if (!queue.offer(event)) {
            dropped.increment();
        }
    }

    private void drain() {
        while (running) {
            try {
                RateGuardEvent event = queue.poll(500, TimeUnit.MILLISECONDS);
                if (event != null) {
                    send(event);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                failed.increment();
                warn(e);
            }
        }
    }

    private void send(RateGuardEvent event) {
        try {
            String key = (event.tenant() == null ? "" : event.tenant()) + ":" + (event.api() == null ? "" : event.api());
            kafka.send(Topics.TRAFFIC, key, mapper.writeValueAsString(event)).whenComplete((result, error) -> {
                if (error != null) {
                    failed.increment();
                    warn(error);
                } else {
                    sent.increment();
                }
            });
        } catch (Exception e) {
            failed.increment();
            warn(e);
        }
    }

    private void warn(Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastWarn > 30_000) {
            lastWarn = now;
            log.warn("Kafka publish problem (events are best-effort and never block requests): {}", t.toString());
        }
    }
}
