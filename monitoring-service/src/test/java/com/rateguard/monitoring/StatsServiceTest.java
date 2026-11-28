package com.rateguard.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StatsServiceTest {

    static final long NOW = 1_800_000_000_000L;
    final Clock clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    final StatsService stats = new StatsService(clock, 240);

    RateGuardEvent summary(String api, String plan, String algorithm, long allowed, long rejected, long minutesAgo, List<String> users) {
        return RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw-1").api(api).plan(plan).algorithm(algorithm)
                .allowed(allowed).rejected(rejected).activeUsers(users).timestamp(NOW - minutesAgo * 60_000)
                .details(Map.of("redisCircuit", "CLOSED")).build();
    }

    @Test
    void aggregatesTotalsPercentagesAndBreakdowns() {
        stats.record(summary("orders", "basic", "token_bucket", 90, 10, 0, List.of("u1", "u2")));
        stats.record(summary("payments", "premium", "sliding_window_log", 40, 60, 1, List.of("u2", "u3")));
        var s = stats.summary(60);
        assertThat(s.allowed()).isEqualTo(130);
        assertThat(s.rejected()).isEqualTo(70);
        assertThat(s.rejectedPercent()).isEqualTo(35.0);
        assertThat(s.activeUsers()).isEqualTo(3);
        assertThat(s.byPlan().get("basic").rejected()).isEqualTo(10);
        assertThat(s.byAlgorithm()).containsKeys("token_bucket", "sliding_window_log");
        assertThat(s.topRejectedApis().get(0).name()).isEqualTo("payments");
        assertThat(s.series()).hasSize(60);
    }

    @Test
    void windowOnlyCoversTheRequestedMinutes() {
        stats.record(summary("orders", "basic", "token_bucket", 10, 0, 30, List.of()));
        assertThat(stats.summary(10).allowed()).isZero();
        assertThat(stats.summary(60).allowed()).isEqualTo(10);
    }

    @Test
    void redisHealthReflectsEachGatewaysCircuitAndStaleness() {
        stats.record(summary("orders", "basic", "token_bucket", 1, 0, 0, List.of()));
        assertThat(stats.redisHealth().status()).isEqualTo("UP");
        stats.record(RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw-2").allowed(1).timestamp(NOW)
                .details(Map.of("redisCircuit", "OPEN")).build());
        assertThat(stats.redisHealth().status()).isEqualTo("DEGRADED");
    }

    @Test
    void anOlderEventNeverOverwritesANewerGatewayReport() {
        stats.record(summary("orders", "basic", "token_bucket", 1, 0, 0, List.of()));        // newest: now, circuit CLOSED
        stats.record(RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw-1").allowed(1).timestamp(NOW - 120_000)
                .details(Map.of("redisCircuit", "OPEN")).build());                              // arrives late, 2 minutes old
        var health = stats.redisHealth();
        assertThat(health.status()).isEqualTo("UP");
        assertThat(health.gateways().get(0).stale()).isFalse();
    }

    @Test
    void emptyStateIsUnknownAndZero() {
        assertThat(stats.redisHealth().status()).isEqualTo("UNKNOWN");
        assertThat(stats.summary(60).rejectedPercent()).isZero();
    }

    @Test
    void offendersAndUtilisationAreSummarised() {
        stats.record(RateGuardEvent.builder(EventType.RATE_LIMIT_EXCEEDED, "gw-1").subject("abc").count(50).timestamp(NOW).build());
        stats.record(RateGuardEvent.builder(EventType.QUOTA_UTILIZATION, "gw-1").subject("abc").ratio(0.95).timestamp(NOW).build());
        var s = stats.summary(5);
        assertThat(s.topOffenders().get(0).count()).isEqualTo(50);
        assertThat(s.highUtilizationUsers()).isEqualTo(1);
    }
}
