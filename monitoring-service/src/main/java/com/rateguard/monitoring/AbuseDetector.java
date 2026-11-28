package com.rateguard.monitoring;

import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Works on the aggregated "rate limit exceeded" events of ALL gateways, so it sees a user's total abuse even when
 * their requests are spread over several gateway instances.
 * SUSPICIOUS_TRAFFIC: one subject collected >= threshold rejections inside the window (re-alerts only after a cooldown).
 * REPEATED_ABUSE:     that subject was flagged suspicious >= N times inside the longer window.
 */
@Component
public class AbuseDetector {

    static final int MAX_SUBJECTS = 10_000;

    private static final class State {
        final Deque<long[]> rejections = new ArrayDeque<>();   // {timestamp, count}
        final Deque<Long> flags = new ArrayDeque<>();
        long lastAlert = 0;
        long lastRepeated = 0;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final AlertPublisher publisher;
    private final AlertStore store;
    private final Clock clock;
    private final long windowMs, cooldownMs, repeatedWindowMs;
    private final long threshold;
    private final int repeatedCount;

    public AbuseDetector(AlertPublisher publisher, AlertStore store, Clock clock,
                         @Value("${rateguard.monitoring.abuse.window-minutes:5}") int windowMinutes,
                         @Value("${rateguard.monitoring.abuse.suspicious-threshold:500}") long threshold,
                         @Value("${rateguard.monitoring.abuse.cooldown-minutes:10}") int cooldownMinutes,
                         @Value("${rateguard.monitoring.abuse.repeated-count:3}") int repeatedCount,
                         @Value("${rateguard.monitoring.abuse.repeated-window-minutes:60}") int repeatedWindowMinutes) {
        this.publisher = publisher;
        this.store = store;
        this.clock = clock;
        this.windowMs = windowMinutes * 60_000L;
        this.threshold = threshold;
        this.cooldownMs = cooldownMinutes * 60_000L;
        this.repeatedCount = repeatedCount;
        this.repeatedWindowMs = repeatedWindowMinutes * 60_000L;
    }

    public void onExceeded(RateGuardEvent e) {
        if (e.type() != EventType.RATE_LIMIT_EXCEEDED || e.subject() == null || "anonymous".equals(e.subject())) {
            return;
        }
        long now = clock.millis();
        State s = states.get(e.subject());
        if (s == null) {
            if (states.size() >= MAX_SUBJECTS) {
                evictIdle(now);
                if (states.size() >= MAX_SUBJECTS) {
                    return;
                }
            }
            s = states.computeIfAbsent(e.subject(), k -> new State());
        }
        synchronized (s) {
            s.rejections.addLast(new long[] {now, e.count()});
            while (!s.rejections.isEmpty() && s.rejections.peekFirst()[0] < now - windowMs) {
                s.rejections.removeFirst();
            }
            long total = s.rejections.stream().mapToLong(r -> r[1]).sum();
            if (total >= threshold && now - s.lastAlert >= cooldownMs) {
                s.lastAlert = now;
                emit(alert(EventType.SUSPICIOUS_TRAFFIC, e, total));
                s.flags.addLast(now);
            }
            while (!s.flags.isEmpty() && s.flags.peekFirst() < now - repeatedWindowMs) {
                s.flags.removeFirst();
            }
            if (s.flags.size() >= repeatedCount && now - s.lastRepeated >= cooldownMs) {
                s.lastRepeated = now;
                emit(alert(EventType.REPEATED_ABUSE, e, s.flags.size()));
            }
        }
    }

    private RateGuardEvent alert(EventType type, RateGuardEvent source, long count) {
        return RateGuardEvent.builder(type, "monitoring-service").tenant(source.tenant()).subject(source.subject())
                .api(source.api()).count(count).timestamp(clock.millis())
                .details(Map.of("windowRejections", String.valueOf(count))).build();
    }

    private void emit(RateGuardEvent alert) {
        store.add(alert);
        publisher.publish(alert);
    }

    private void evictIdle(long now) {
        states.entrySet().removeIf(en -> {
            synchronized (en.getValue()) {
                State s = en.getValue();
                return (s.rejections.isEmpty() || s.rejections.peekLast()[0] < now - windowMs) && s.flags.isEmpty();
            }
        });
    }
}
