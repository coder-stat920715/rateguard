package com.rateguard.apigateway.policy;

import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.common.ratelimit.RateLimitRule;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * Local, lock-free copy of the active policies. Safe invalidation rules:
 * (1) a new snapshot is fully parsed and validated first; one bad policy rejects the WHOLE snapshot and the last good one stays;
 * (2) versions only move forward, so a delayed or duplicated message can never roll policies back;
 * (3) the swap is a single atomic reference write: a request sees either the old or the new policy set, never a mix.
 */
@Component
public class PolicyCache {

    public record Resolved(PolicyDto dto, RateLimitRule rule) {
    }

    public record Snapshot(long version, List<Resolved> policies) {
    }

    private final AtomicReference<Snapshot> current = new AtomicReference<>(build(0, DefaultPolicies.build()));

    public PolicyCache(MeterRegistry meters) {
        Gauge.builder("rateguard.policy.version", current, ref -> ref.get().version()).register(meters);
    }

    public Snapshot current() {
        return current.get();
    }

    /** @return true if the snapshot was applied, false if it was older or equal to the current version
     *  @throws IllegalArgumentException if any policy is invalid (nothing is applied) */
    public boolean replace(PolicySnapshotDto dto) {
        Snapshot next = build(dto.version(), dto.policies() == null ? List.of() : dto.policies());
        while (true) {
            Snapshot cur = current.get();
            if (dto.version() <= cur.version()) {
                return false;
            }
            if (current.compareAndSet(cur, next)) {
                return true;
            }
        }
    }

    private static Snapshot build(long version, List<PolicyDto> policies) {
        List<Resolved> resolved = policies.stream()
                .filter(PolicyDto::enabled)
                .map(p -> new Resolved(p, p.toRule()))
                .toList();
        return new Snapshot(version, resolved);
    }
}
