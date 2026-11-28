package com.rateguard.common.event;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One flexible, flat event envelope for every RateGuard event (JSON on Kafka). Contains no raw IPs, tokens or e-mail
 * addresses: {@code subject} is a short hash of the user id.
 */
public record RateGuardEvent(
        String eventId,
        EventType type,
        long timestamp,
        String source,
        String tenant,
        String subject,
        String api,
        String plan,
        String algorithm,
        long count,
        long allowed,
        long rejected,
        long degraded,
        double ratio,
        List<String> activeUsers,
        Map<String, String> details) {

    public static Builder builder(EventType type, String source) {
        return new Builder(type, source);
    }

    public static final class Builder {
        private final EventType type;
        private final String source;
        private String tenant;
        private String subject;
        private String api;
        private String plan;
        private String algorithm;
        private long count;
        private long allowed;
        private long rejected;
        private long degraded;
        private double ratio;
        private List<String> activeUsers = List.of();
        private Map<String, String> details = Map.of();
        private long timestamp = System.currentTimeMillis();

        private Builder(EventType type, String source) {
            this.type = type;
            this.source = source;
        }

        public Builder tenant(String v) { this.tenant = v; return this; }
        public Builder subject(String v) { this.subject = v; return this; }
        public Builder api(String v) { this.api = v; return this; }
        public Builder plan(String v) { this.plan = v; return this; }
        public Builder algorithm(String v) { this.algorithm = v; return this; }
        public Builder count(long v) { this.count = v; return this; }
        public Builder allowed(long v) { this.allowed = v; return this; }
        public Builder rejected(long v) { this.rejected = v; return this; }
        public Builder degraded(long v) { this.degraded = v; return this; }
        public Builder ratio(double v) { this.ratio = v; return this; }
        public Builder activeUsers(List<String> v) { this.activeUsers = v == null ? List.of() : List.copyOf(v); return this; }
        public Builder details(Map<String, String> v) { this.details = v == null ? Map.of() : Map.copyOf(v); return this; }
        public Builder timestamp(long v) { this.timestamp = v; return this; }

        public RateGuardEvent build() {
            return new RateGuardEvent(UUID.randomUUID().toString(), type, timestamp, source, tenant, subject, api, plan,
                    algorithm, count, allowed, rejected, degraded, ratio, activeUsers, details);
        }
    }
}
