package com.rateguard.ratelimitconfig.service;

import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.ratelimitconfig.domain.PolicyRepository;
import com.rateguard.ratelimitconfig.domain.PolicyVersionRepository;
import com.rateguard.ratelimitconfig.domain.RateLimitPolicy;
import com.rateguard.ratelimitconfig.web.PolicyMapper;
import com.rateguard.ratelimitconfig.web.PolicyRequest;
import com.rateguard.ratelimitconfig.web.PolicyResponse;
import java.time.Clock;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every write bumps the global policy version under a row lock in the SAME transaction, then announces the change
 * after commit. Gateways refresh on the announcement and also poll the version, so a lost message only delays a change.
 */
@Service
public class PolicyService {

    private final PolicyRepository policies;
    private final PolicyVersionRepository versions;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public PolicyService(PolicyRepository policies, PolicyVersionRepository versions, ApplicationEventPublisher events, Clock clock) {
        this.policies = policies;
        this.versions = versions;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public PolicyResponse create(PolicyRequest request, String admin) {
        long version = versions.lockCurrent().increment();
        var c = PolicyMapper.canonical(request, version);
        RateLimitPolicy p = new RateLimitPolicy(clock.instant());
        p.apply(request.tenant(), c.scope(), request.plan(), request.api(), c.algorithm(), c.capacity(), c.refillPerSecond(),
                c.windowSeconds(), c.enabled(), version, admin, clock.instant());
        p = policies.saveAndFlush(p);
        events.publishEvent(new PolicyChangedEvent(version, "CREATED", p.getId(), admin));
        return PolicyResponse.from(p);
    }

    @Transactional
    public PolicyResponse update(long id, PolicyRequest request, String admin) {
        RateLimitPolicy p = policies.findById(id).orElseThrow(() -> new NoSuchElementException("policy " + id));
        long version = versions.lockCurrent().increment();
        var c = PolicyMapper.canonical(request, version);
        p.apply(request.tenant(), c.scope(), request.plan(), request.api(), c.algorithm(), c.capacity(), c.refillPerSecond(),
                c.windowSeconds(), c.enabled(), version, admin, clock.instant());
        events.publishEvent(new PolicyChangedEvent(version, "UPDATED", id, admin));
        return PolicyResponse.from(p);
    }

    @Transactional
    public void delete(long id, String admin) {
        RateLimitPolicy p = policies.findById(id).orElseThrow(() -> new NoSuchElementException("policy " + id));
        long version = versions.lockCurrent().increment();
        policies.delete(p);
        events.publishEvent(new PolicyChangedEvent(version, "DELETED", id, admin));
    }

    @Transactional(readOnly = true)
    public List<PolicyResponse> list() {
        return policies.findAll().stream().map(PolicyResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public PolicyResponse get(long id) {
        return policies.findById(id).map(PolicyResponse::from).orElseThrow(() -> new NoSuchElementException("policy " + id));
    }

    /** What gateways enforce: enabled policies at the current version (one consistent read). */
    @Transactional(readOnly = true)
    public PolicySnapshotDto snapshot() {
        long version = versions.currentVersion();
        return new PolicySnapshotDto(version, policies.findByEnabledTrueOrderByIdAsc().stream().map(PolicyResponse::toDto).toList());
    }
}
