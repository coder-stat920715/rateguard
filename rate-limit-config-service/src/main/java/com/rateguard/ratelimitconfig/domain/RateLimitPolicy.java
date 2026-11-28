package com.rateguard.ratelimitconfig.domain;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "rate_limit_policies")
public class RateLimitPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String tenant;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Scope scope;
    private String plan;
    private String api;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Algorithm algorithm;
    @Column(nullable = false)
    private long capacity;
    @Column(name = "refill_per_second", nullable = false)
    private double refillPerSecond;
    @Column(name = "window_seconds", nullable = false)
    private long windowSeconds;
    @Column(nullable = false)
    private boolean enabled;
    @Column(nullable = false)
    private long version;
    @Column(name = "updated_by", nullable = false)
    private String updatedBy;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RateLimitPolicy() {
    }

    public RateLimitPolicy(Instant now) {
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Replaces every configurable field (PUT semantics). The caller has already validated the numbers. */
    public void apply(String tenant, Scope scope, String plan, String api, Algorithm algorithm, long capacity,
                      double refillPerSecond, long windowSeconds, boolean enabled, long version, String updatedBy, Instant now) {
        this.tenant = tenant;
        this.scope = scope;
        this.plan = plan;
        this.api = api;
        this.algorithm = algorithm;
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
        this.windowSeconds = windowSeconds;
        this.enabled = enabled;
        this.version = version;
        this.updatedBy = updatedBy;
        this.updatedAt = now;
    }

    public Long getId() { return id; }
    public String getTenant() { return tenant; }
    public Scope getScope() { return scope; }
    public String getPlan() { return plan; }
    public String getApi() { return api; }
    public Algorithm getAlgorithm() { return algorithm; }
    public long getCapacity() { return capacity; }
    public double getRefillPerSecond() { return refillPerSecond; }
    public long getWindowSeconds() { return windowSeconds; }
    public boolean isEnabled() { return enabled; }
    public long getVersion() { return version; }
    public String getUpdatedBy() { return updatedBy; }
    public Instant getUpdatedAt() { return updatedAt; }
}
