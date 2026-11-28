package com.rateguard.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AbuseDetectorTest {

    final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
    };
    final List<RateGuardEvent> published = new ArrayList<>();
    final AlertStore store = new AlertStore();
    // threshold 100 rejections / 5 min, cooldown 10 min, 3 flags within 60 min = repeated abuse
    final AbuseDetector detector = new AbuseDetector(published::add, store, clock, 5, 100, 10, 3, 60);

    RateGuardEvent exceeded(String subject, long count) {
        return RateGuardEvent.builder(EventType.RATE_LIMIT_EXCEEDED, "gw").tenant("acme").subject(subject).api("orders").count(count).build();
    }

    void advance(Duration d) {
        now.addAndGet(d.toMillis());
    }

    @Test
    void belowThresholdNothingHappens() {
        detector.onExceeded(exceeded("u1", 99));
        assertThat(published).isEmpty();
    }

    @Test
    void crossingTheThresholdRaisesOneSuspiciousTrafficAlertAndRespectsTheCooldown() {
        detector.onExceeded(exceeded("u1", 60));
        advance(Duration.ofSeconds(30));
        detector.onExceeded(exceeded("u1", 60));
        assertThat(published).hasSize(1);
        assertThat(published.get(0).type()).isEqualTo(EventType.SUSPICIOUS_TRAFFIC);
        assertThat(published.get(0).subject()).isEqualTo("u1");
        advance(Duration.ofSeconds(30));
        detector.onExceeded(exceeded("u1", 500));   // still inside the cooldown
        assertThat(published).hasSize(1);
        assertThat(store.recent(10)).hasSize(1);
    }

    @Test
    void rejectionsOutsideTheWindowDoNotAddUp() {
        detector.onExceeded(exceeded("u1", 90));
        advance(Duration.ofMinutes(6));
        detector.onExceeded(exceeded("u1", 90));
        assertThat(published).isEmpty();
    }

    @Test
    void repeatedlyBeingFlaggedBecomesRepeatedAbuse() {
        for (int i = 0; i < 3; i++) {
            detector.onExceeded(exceeded("u1", 150));
            advance(Duration.ofMinutes(11));   // past the cooldown, so each round can flag again
        }
        assertThat(published).extracting(RateGuardEvent::type)
                .containsExactly(EventType.SUSPICIOUS_TRAFFIC, EventType.SUSPICIOUS_TRAFFIC, EventType.SUSPICIOUS_TRAFFIC, EventType.REPEATED_ABUSE);
    }

    @Test
    void subjectsAreTrackedIndependentlyAndAnonymousIsIgnored() {
        detector.onExceeded(exceeded("u1", 80));
        detector.onExceeded(exceeded("u2", 80));
        detector.onExceeded(exceeded("anonymous", 10_000));
        assertThat(published).isEmpty();
    }
}
