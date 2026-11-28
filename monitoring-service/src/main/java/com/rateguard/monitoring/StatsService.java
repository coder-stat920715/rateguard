package com.rateguard.monitoring;

import com.rateguard.common.event.RateGuardEvent;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Rolling per-minute statistics built from gateway events. Held in memory on purpose (a dashboard, not an audit trail):
 * bounded by the retention window; Prometheus/Grafana hold the long-term history. Restarting loses the window.
 */
@Service
public class StatsService {

    public record Pair(long allowed, long rejected) { }
    public record Point(long minute, long allowed, long rejected, long degraded) { }
    public record NamedCount(String name, long count) { }
    public record GatewayHealth(String gatewayId, String redisCircuit, long lastSeenMillis, boolean stale) { }
    public record RedisHealth(String status, List<GatewayHealth> gateways) { }
    public record Summary(long allowed, long rejected, long degraded, double rejectedPercent, long activeUsers, long highUtilizationUsers,
                          List<Point> series, Map<String, Pair> byPlan, Map<String, Pair> byAlgorithm, Map<String, Pair> byApi,
                          List<NamedCount> topRejectedApis, List<NamedCount> topOffenders) { }

    static final class Counts {
        final LongAdder allowed = new LongAdder();
        final LongAdder rejected = new LongAdder();
        final LongAdder degraded = new LongAdder();
    }

    static final class Bucket {
        final Counts total = new Counts();
        final Map<String, Counts> byApi = new ConcurrentHashMap<>();
        final Map<String, Counts> byPlan = new ConcurrentHashMap<>();
        final Map<String, Counts> byAlgorithm = new ConcurrentHashMap<>();
        final Set<String> users = ConcurrentHashMap.newKeySet();
        final Map<String, LongAdder> offenders = new ConcurrentHashMap<>();
        final Map<String, Double> utilization = new ConcurrentHashMap<>();
    }

    private static final long STALE_AFTER_MS = 30_000;
    private static final int MAX_KEYS_PER_BUCKET = 5000;

    private final ConcurrentSkipListMap<Long, Bucket> buckets = new ConcurrentSkipListMap<>();
    private final Map<String, GatewayHealth> gateways = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int retentionMinutes;

    public StatsService(Clock clock, @Value("${rateguard.monitoring.retention-minutes:240}") int retentionMinutes) {
        this.clock = clock;
        this.retentionMinutes = retentionMinutes;
    }

    public void record(RateGuardEvent e) {
        long minute = e.timestamp() / 60_000;
        Bucket b = buckets.computeIfAbsent(minute, m -> new Bucket());
        switch (e.type()) {
            case TRAFFIC_SUMMARY -> {
                add(b.total, e.allowed(), e.rejected(), e.degraded());
                add(b.byApi.computeIfAbsent(nz(e.api()), k -> new Counts()), e.allowed(), e.rejected(), e.degraded());
                add(b.byPlan.computeIfAbsent(nz(e.plan()), k -> new Counts()), e.allowed(), e.rejected(), e.degraded());
                add(b.byAlgorithm.computeIfAbsent(nz(e.algorithm()), k -> new Counts()), e.allowed(), e.rejected(), e.degraded());
                if (e.activeUsers() != null) {
                    b.users.addAll(e.activeUsers());
                }
                String circuit = e.details() == null ? null : e.details().get("redisCircuit");
                // Events of one gateway can arrive out of order (several partitions): keep the NEWEST report, not the last one seen.
                GatewayHealth report = new GatewayHealth(nz(e.source()), circuit == null ? "UNKNOWN" : circuit, e.timestamp(), false);
                gateways.merge(report.gatewayId(), report, (old, fresh) -> fresh.lastSeenMillis() >= old.lastSeenMillis() ? fresh : old);
            }
            case RATE_LIMIT_EXCEEDED -> {
                if (b.offenders.size() < MAX_KEYS_PER_BUCKET || b.offenders.containsKey(nz(e.subject()))) {
                    b.offenders.computeIfAbsent(nz(e.subject()), k -> new LongAdder()).add(e.count());
                }
            }
            case QUOTA_UTILIZATION -> {
                if (b.utilization.size() < MAX_KEYS_PER_BUCKET) {
                    b.utilization.merge(nz(e.subject()), e.ratio(), Math::max);
                }
            }
            default -> { }
        }
        prune();
    }

    public Summary summary(int minutes) {
        long now = clock.millis() / 60_000;
        long from = now - Math.max(1, Math.min(minutes, retentionMinutes)) + 1;
        long allowed = 0, rejected = 0, degraded = 0;
        List<Point> series = new ArrayList<>();
        Map<String, long[]> byPlan = new LinkedHashMap<>(), byAlg = new LinkedHashMap<>(), byApi = new LinkedHashMap<>();
        Map<String, Long> offenders = new LinkedHashMap<>();
        Set<String> active = new HashSet<>(), highUtil = new HashSet<>();
        for (long m = from; m <= now; m++) {
            Bucket b = buckets.get(m);
            long a = b == null ? 0 : b.total.allowed.sum(), r = b == null ? 0 : b.total.rejected.sum(), d = b == null ? 0 : b.total.degraded.sum();
            series.add(new Point(m * 60_000, a, r, d));
            allowed += a; rejected += r; degraded += d;
            if (b == null) {
                continue;
            }
            merge(byPlan, b.byPlan); merge(byAlg, b.byAlgorithm); merge(byApi, b.byApi);
            b.offenders.forEach((k, v) -> offenders.merge(k, v.sum(), Long::sum));
            if (m > now - 5) {
                active.addAll(b.users);
            }
            b.utilization.forEach((k, v) -> highUtil.add(k));
        }
        long total = allowed + rejected;
        double pct = total == 0 ? 0 : Math.round(rejected * 10000.0 / total) / 100.0;
        List<NamedCount> topApis = byApi.entrySet().stream().filter(e -> e.getValue()[1] > 0)
                .map(e -> new NamedCount(e.getKey(), e.getValue()[1])).sorted(Comparator.comparingLong(NamedCount::count).reversed()).limit(5).toList();
        List<NamedCount> topOff = offenders.entrySet().stream().map(e -> new NamedCount(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingLong(NamedCount::count).reversed()).limit(10).toList();
        return new Summary(allowed, rejected, degraded, pct, active.size(), highUtil.size(), series, pairs(byPlan), pairs(byAlg), pairs(byApi), topApis, topOff);
    }

    public RedisHealth redisHealth() {
        long now = clock.millis();
        List<GatewayHealth> list = gateways.values().stream()
                .map(g -> new GatewayHealth(g.gatewayId(), g.redisCircuit(), g.lastSeenMillis(), now - g.lastSeenMillis() > STALE_AFTER_MS))
                .sorted(Comparator.comparing(GatewayHealth::gatewayId)).toList();
        String status = list.isEmpty() ? "UNKNOWN"
                : list.stream().allMatch(g -> g.redisCircuit().equals("CLOSED") && !g.stale()) ? "UP" : "DEGRADED";
        return new RedisHealth(status, list);
    }

    private void prune() {
        long oldest = clock.millis() / 60_000 - retentionMinutes;
        buckets.headMap(oldest, false).clear();
    }

    private static void add(Counts c, long allowed, long rejected, long degraded) {
        c.allowed.add(allowed);
        c.rejected.add(rejected);
        c.degraded.add(degraded);
    }

    private static void merge(Map<String, long[]> target, Map<String, Counts> source) {
        source.forEach((k, v) -> {
            long[] t = target.computeIfAbsent(k, x -> new long[2]);
            t[0] += v.allowed.sum();
            t[1] += v.rejected.sum();
        });
    }

    private static Map<String, Pair> pairs(Map<String, long[]> m) {
        Map<String, Pair> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, new Pair(v[0], v[1])));
        return out;
    }

    private static String nz(String s) {
        return s == null || s.isBlank() ? "unknown" : s;
    }
}
