package com.rateguard.apigateway.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rateguard.apigateway.ratelimit.GuardedRateLimiter;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrafficAggregatorTest {

    final List<RateGuardEvent> sent = new ArrayList<>();
    TrafficAggregator aggregator;

    @BeforeEach
    void setUp() {
        GuardedRateLimiter guard = mock(GuardedRateLimiter.class);
        when(guard.circuitState()).thenReturn(CircuitBreaker.State.CLOSED);
        aggregator = new TrafficAggregator(sent::add, guard, new SimpleMeterRegistry());
    }

    @Test
    void thousandRejectionsBecomeOneEventNotAThousand() {
        for (int i = 0; i < 1000; i++) {
            aggregator.onDecision("orders", "basic", "token_bucket", "rejected", "u1hash");
            aggregator.onRejection("acme", "u1hash", "orders", "user");
        }
        aggregator.flush();
        assertThat(sent.stream().filter(e -> e.type() == EventType.RATE_LIMIT_EXCEEDED)).hasSize(1);
        RateGuardEvent exceeded = sent.stream().filter(e -> e.type() == EventType.RATE_LIMIT_EXCEEDED).findFirst().orElseThrow();
        assertThat(exceeded.count()).isEqualTo(1000);
        assertThat(exceeded.subject()).isEqualTo("u1hash");
        RateGuardEvent summary = sent.stream().filter(e -> e.type() == EventType.TRAFFIC_SUMMARY).findFirst().orElseThrow();
        assertThat(summary.rejected()).isEqualTo(1000);
        assertThat(summary.details()).containsEntry("redisCircuit", "CLOSED");
    }

    @Test
    void countsResetAfterEachFlush() {
        aggregator.onDecision("orders", "basic", "token_bucket", "allowed", "u1");
        aggregator.flush();
        sent.clear();
        aggregator.flush();
        assertThat(sent).isEmpty();
    }

    @Test
    void onlyHighUtilisationProducesAnEvent() {
        aggregator.onUtilization("acme", "u1", "orders", 100, 50);   // 50% used
        aggregator.onUtilization("acme", "u2", "orders", 100, 10);   // 90% used
        aggregator.flush();
        var util = sent.stream().filter(e -> e.type() == EventType.QUOTA_UTILIZATION).toList();
        assertThat(util).hasSize(1);
        assertThat(util.get(0).subject()).isEqualTo("u2");
        assertThat(util.get(0).ratio()).isEqualTo(0.9);
    }

    @Test
    void rejectionKeysAreBoundedSoMemoryCannotGrowWithoutLimit() {
        for (int i = 0; i < TrafficAggregator.MAX_REJECTION_KEYS + 500; i++) {
            aggregator.onRejection("acme", "user" + i, "orders", "user");
        }
        aggregator.flush();
        assertThat(sent.stream().filter(e -> e.type() == EventType.RATE_LIMIT_EXCEEDED).count())
                .isEqualTo(TrafficAggregator.MAX_REJECTION_KEYS);
    }

    @Test
    void pseudonymsAreStableAndDoNotContainTheOriginal() {
        assertThat(Pseudonyms.hash("user-123")).isEqualTo(Pseudonyms.hash("user-123")).hasSize(12).doesNotContain("user");
        assertThat(Pseudonyms.hash(null)).isEqualTo("anonymous");
    }
}
