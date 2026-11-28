package com.rateguard.apigateway.events;

import com.rateguard.apigateway.ratelimit.GuardedRateLimiter;
import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Per-request counting is in memory only. Every few seconds the counts are flushed as a handful of aggregated events:
 * one traffic summary per (api, plan, algorithm), one "exceeded" event per offending user and API (not one per rejected
 * request), and quota-utilisation events for users above 80% of a limit. All maps are bounded.
 */
@Component
public class TrafficAggregator {

    static final int MAX_REJECTION_KEYS = 5000;
    static final int MAX_UTILIZATION_KEYS = 2000;
    static final int MAX_ACTIVE_USERS = 500;
    static final double UTILIZATION_THRESHOLD = 0.8;

    record Dim(String api, String plan, String algorithm) { }
    record RejKey(String tenant, String subject, String api, String scope) { }
    record UtilKey(String tenant, String subject, String api) { }
    static final class Counts { final LongAdder allowed = new LongAdder(); final LongAdder rejected = new LongAdder(); final LongAdder degraded = new LongAdder(); }

    private final EventSink sink;
    private final GuardedRateLimiter guard;
    private final String gatewayId;
    private final Counter overflow;
    private final Map<Dim, Counts> traffic = new ConcurrentHashMap<>();
    private final Map<RejKey, LongAdder> rejections = new ConcurrentHashMap<>();
    private final Map<UtilKey, Double> utilization = new ConcurrentHashMap<>();
    private final Set<String> activeUsers = ConcurrentHashMap.newKeySet();

    public TrafficAggregator(EventSink sink, GuardedRateLimiter guard, MeterRegistry meters) {
        this.sink = sink;
        this.guard = guard;
        this.overflow = meters.counter("rateguard.events.aggregation.overflow");
        this.gatewayId = hostname() + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    /** @param outcome allowed | rejected | degraded_open | degraded_closed */
    public void onDecision(String api, String plan, String algorithm, String outcome, String userHash) {
        Counts c = traffic.computeIfAbsent(new Dim(api, plan, algorithm), d -> new Counts());
        switch (outcome) {
            case "allowed" -> c.allowed.increment();
            case "rejected" -> c.rejected.increment();
            default -> c.degraded.increment();
        }
        if (userHash != null && activeUsers.size() < MAX_ACTIVE_USERS) {
            activeUsers.add(userHash);
        }
    }

    public void onRejection(String tenant, String userHash, String api, String scope) {
        RejKey key = new RejKey(tenant, userHash, api, scope);
        LongAdder adder = rejections.get(key);
        if (adder == null) {
            if (rejections.size() >= MAX_REJECTION_KEYS) {
                overflow.increment();
                return;
            }
            adder = rejections.computeIfAbsent(key, k -> new LongAdder());
        }
        adder.increment();
    }

    public void onUtilization(String tenant, String userHash, String api, long limit, long remaining) {
        if (limit <= 0) {
            return;
        }
        double used = (double) (limit - remaining) / limit;
        if (used < UTILIZATION_THRESHOLD) {
            return;
        }
        UtilKey key = new UtilKey(tenant, userHash, api);
        if (!utilization.containsKey(key) && utilization.size() >= MAX_UTILIZATION_KEYS) {
            overflow.increment();
            return;
        }
        utilization.merge(key, used, Math::max);
    }

    @Scheduled(fixedDelayString = "${rateguard.events.flush-millis:5000}", initialDelayString = "${rateguard.events.flush-millis:5000}")
    public void flush() {
        List<String> users = new ArrayList<>(activeUsers);
        activeUsers.clear();
        boolean first = true;
        for (Map.Entry<Dim, Counts> e : traffic.entrySet()) {
            long allowed = e.getValue().allowed.sumThenReset();
            long rejected = e.getValue().rejected.sumThenReset();
            long degraded = e.getValue().degraded.sumThenReset();
            if (allowed + rejected + degraded == 0) {
                continue;
            }
            sink.publish(RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, gatewayId)
                    .api(e.getKey().api()).plan(e.getKey().plan()).algorithm(e.getKey().algorithm())
                    .allowed(allowed).rejected(rejected).degraded(degraded)
                    .activeUsers(first ? users : List.of())
                    .details(Map.of("redisCircuit", guard.circuitState().name()))
                    .build());
            first = false;
        }
        for (RejKey key : new ArrayList<>(rejections.keySet())) {
            LongAdder adder = rejections.remove(key);
            if (adder != null && adder.sum() > 0) {
                sink.publish(RateGuardEvent.builder(EventType.RATE_LIMIT_EXCEEDED, gatewayId)
                        .tenant(key.tenant()).subject(key.subject()).api(key.api()).count(adder.sum())
                        .details(Map.of("scope", key.scope())).build());
            }
        }
        for (UtilKey key : new ArrayList<>(utilization.keySet())) {
            Double used = utilization.remove(key);
            if (used != null) {
                sink.publish(RateGuardEvent.builder(EventType.QUOTA_UTILIZATION, gatewayId)
                        .tenant(key.tenant()).subject(key.subject()).api(key.api()).ratio(used).build());
            }
        }
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "gateway";
        }
    }
}
