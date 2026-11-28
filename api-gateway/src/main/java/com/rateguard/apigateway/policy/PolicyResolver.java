package com.rateguard.apigateway.policy;

import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RedisKeyBuilder;
import com.rateguard.common.ratelimit.Scope;
import com.rateguard.apigateway.ratelimit.CombinedRateLimiter;
import com.rateguard.apigateway.ratelimit.PolicyCheck;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns the active policies plus the caller's identity into the list of checks a request must pass.
 * A request must satisfy EVERY applicable policy (global, tenant, plan, user, IP, API, service).
 */
@Component
public class PolicyResolver {

    private static final Logger log = LoggerFactory.getLogger(PolicyResolver.class);

    /** @param combinable checked together atomically; @param queued leaky-bucket-queue policies (return a delay, checked separately) */
    public record Resolution(List<PolicyCheck> combinable, List<PolicyCheck> queued) {
        public boolean isEmpty() {
            return combinable.isEmpty() && queued.isEmpty();
        }
    }

    private final PolicyCache cache;

    public PolicyResolver(PolicyCache cache) {
        this.cache = cache;
    }

    public Resolution resolve(RequestContext ctx) {
        // Two policies that resolve to the same Redis key (overlapping admin config) keep only the stricter one.
        Map<String, PolicyCheck> combinable = new LinkedHashMap<>();
        Map<String, PolicyCheck> queued = new LinkedHashMap<>();
        for (PolicyCache.Resolved p : cache.current().policies()) {
            PolicyDto d = p.dto();
            if (!matches(d, ctx)) {
                continue;
            }
            String subject = subject(d, ctx);
            if (subject == null) {
                continue;   // e.g. a USER policy for an anonymous request
            }
            String api = d.scope() == Scope.SERVICE || d.api() == null ? "all" : d.api();
            RateLimitKey key = new RateLimitKey(ctx.tenant() != null ? ctx.tenant() : "public", d.scope(), subject, api);
            PolicyCheck check = new PolicyCheck(key, p.rule(), 1);
            Map<String, PolicyCheck> target = d.algorithm() == Algorithm.LEAKY_BUCKET_QUEUE ? queued : combinable;
            target.merge(RedisKeyBuilder.build(key, d.algorithm()), check,
                    (a, b) -> a.rule().capacity() <= b.rule().capacity() ? a : b);
        }
        List<PolicyCheck> checks = List.copyOf(combinable.values());
        if (checks.size() > CombinedRateLimiter.MAX_POLICIES) {
            log.warn("{} policies apply to one request; only the first {} are enforced", checks.size(), CombinedRateLimiter.MAX_POLICIES);
            checks = checks.subList(0, CombinedRateLimiter.MAX_POLICIES);
        }
        return new Resolution(checks, List.copyOf(queued.values()));
    }

    private static boolean matches(PolicyDto d, RequestContext ctx) {
        if (d.tenant() != null && !d.tenant().equals(ctx.tenant())) {
            return false;
        }
        if (d.plan() != null && !d.plan().equalsIgnoreCase(ctx.plan())) {
            return false;
        }
        if (d.api() != null) {
            String target = d.scope() == Scope.SERVICE ? ctx.service() : ctx.api();
            return d.api().equals(target);
        }
        return true;
    }

    private static String subject(PolicyDto d, RequestContext ctx) {
        return switch (d.scope()) {
            case GLOBAL -> "app";
            case TENANT -> ctx.tenant();
            case PLAN -> ctx.plan();
            case USER, CUSTOMER -> ctx.userId();
            case IP -> ctx.ip();
            case API -> ctx.api();
            case SERVICE -> ctx.service();
        };
    }
}
