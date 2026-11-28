package com.rateguard.apigateway.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.apigateway.events.Pseudonyms;
import com.rateguard.apigateway.events.TrafficAggregator;
import com.rateguard.apigateway.metrics.GatewayMetrics;
import com.rateguard.apigateway.policy.PolicyResolver;
import com.rateguard.apigateway.policy.RequestContext;
import com.rateguard.apigateway.ratelimit.AdmissionDelay;
import com.rateguard.apigateway.ratelimit.ApiNames;
import com.rateguard.apigateway.ratelimit.ClientIpResolver;
import com.rateguard.apigateway.ratelimit.GuardedDecision;
import com.rateguard.apigateway.ratelimit.GuardedRateLimiter;
import com.rateguard.apigateway.ratelimit.PolicyCheck;
import com.rateguard.apigateway.ratelimit.RateLimiterRegistry;
import com.rateguard.apigateway.security.ErrorResponses;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitDecision;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Every request must pass ALL applicable policies (global, tenant, plan, user, IP, API, service) BEFORE it is routed.
 * Authentication has already happened (Spring Security runs first), so the identity comes from the verified JWT only.
 */
@Component
public class RateLimitGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RateLimitGlobalFilter.class);
    static final String RATE_LIMITED_MESSAGE = "API rate limit exceeded";

    private final PolicyResolver resolver;
    private final GuardedRateLimiter guard;
    private final RateLimiterRegistry registry;
    private final ClientIpResolver ips;
    private final GatewayMetrics metrics;
    private final TrafficAggregator traffic;
    private final ObjectMapper mapper;
    private final boolean enabled;

    public RateLimitGlobalFilter(PolicyResolver resolver, GuardedRateLimiter guard, RateLimiterRegistry registry,
                                 ClientIpResolver ips, GatewayMetrics metrics, TrafficAggregator traffic, ObjectMapper mapper,
                                 @Value("${rateguard.ratelimit.enabled:true}") boolean enabled) {
        this.resolver = resolver;
        this.guard = guard;
        this.registry = registry;
        this.ips = ips;
        this.metrics = metrics;
        this.traffic = traffic;
        this.mapper = mapper;
        this.enabled = enabled;
        if (!enabled) {
            log.warn("RATE LIMITING IS DISABLED (rateguard.ratelimit.enabled=false). Never run production like this.");
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!enabled) {
            return chain.filter(exchange);
        }
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(a -> a instanceof JwtAuthenticationToken)
                .map(a -> ((JwtAuthenticationToken) a).getToken())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(jwt -> enforce(exchange, chain, jwt.orElse(null)));
    }

    private Mono<Void> enforce(ServerWebExchange exchange, GatewayFilterChain chain, Jwt jwt) {
        String api = ApiNames.fromPath(exchange.getRequest().getPath().value());
        String tenant = jwt == null ? null : jwt.getClaimAsString("tenant");
        String userId = jwt == null ? null : jwt.getSubject();
        String plan = jwt == null ? null : jwt.getClaimAsString("plan");
        RequestContext ctx = new RequestContext(tenant, userId, plan, ips.resolve(exchange.getRequest()), api, ApiNames.serviceFor(api));
        PolicyResolver.Resolution resolution = resolver.resolve(ctx);
        if (resolution.isEmpty()) {
            return chain.filter(exchange);
        }
        String userHash = userId == null ? null : Pseudonyms.hash(userId);
        long started = System.nanoTime();
        Mono<Optional<GuardedDecision>> combined = resolution.combinable().isEmpty()
                ? Mono.just(Optional.empty())
                : Mono.fromCompletionStage(() -> guard.check(api, resolution.combinable())).map(Optional::of);
        return combined.flatMap(opt -> {
            metrics.limiterDuration(api, System.nanoTime() - started);
            if (opt.isPresent()) {
                GuardedDecision g = opt.get();
                Algorithm algorithm = g.decisiveIndex() >= 0 ? resolution.combinable().get(g.decisiveIndex()).rule().algorithm() : null;
                String algTag = algorithm == null ? "none" : algorithm.name().toLowerCase(java.util.Locale.ROOT);
                if (g.degraded()) {
                    String outcome = g.allowed() ? "degraded_open" : "degraded_closed";
                    metrics.request(api, plan, algTag, outcome);
                    traffic.onDecision(api, GatewayMetrics.planTag(plan), algTag, outcome, userHash);
                    if (!g.allowed()) {
                        return unavailable(exchange, g);
                    }
                    exchange.getResponse().getHeaders().set("X-RateLimit-Status", "degraded");
                } else if (!g.allowed()) {
                    String scope = resolution.combinable().get(g.decisiveIndex()).key().scope().code();
                    metrics.request(api, plan, algTag, "rejected");
                    traffic.onDecision(api, GatewayMetrics.planTag(plan), algTag, "rejected", userHash);
                    traffic.onRejection(tenant == null ? "public" : tenant, userHash == null ? "anonymous" : userHash, api, scope);
                    return tooManyRequests(exchange, g.decision());
                } else {
                    metrics.request(api, plan, algTag, "allowed");
                    traffic.onDecision(api, GatewayMetrics.planTag(plan), algTag, "allowed", userHash);
                    traffic.onUtilization(tenant == null ? "public" : tenant, userHash == null ? "anonymous" : userHash, api,
                            g.decision().limit(), g.decision().remaining());
                    setHeaders(exchange, g.decision());
                }
            }
            return resolution.queued().isEmpty() ? chain.filter(exchange) : shaped(exchange, chain, api, plan, resolution.queued());
        });
    }

    /** Leaky-bucket-queue policies: reserve a slot in the queue, then hold the request until it is due. */
    private Mono<Void> shaped(ServerWebExchange exchange, GatewayFilterChain chain, String api, String plan, List<PolicyCheck> queued) {
        return Flux.fromIterable(queued)
                .concatMap(pc -> Mono.fromCompletionStage(() -> guard.checkSingle(api, registry.get(Algorithm.LEAKY_BUCKET_QUEUE),
                        pc.key(), pc.rule(), pc.permits())))
                .collectList()
                .flatMap(results -> {
                    for (GuardedDecision g : results) {
                        if (g.degraded() && !g.allowed()) {
                            metrics.request(api, plan, "leaky_bucket_queue", "degraded_closed");
                            return unavailable(exchange, g);
                        }
                        if (!g.allowed()) {
                            metrics.request(api, plan, "leaky_bucket_queue", "rejected");
                            return tooManyRequests(exchange, g.decision());
                        }
                    }
                    RateLimitDecision longest = results.stream().map(GuardedDecision::decision)
                            .max(java.util.Comparator.comparingLong(RateLimitDecision::delayMillis)).orElseThrow();
                    metrics.request(api, plan, "leaky_bucket_queue", "allowed");
                    return AdmissionDelay.awaitTurn(longest).then(Mono.defer(() -> chain.filter(exchange)));
                });
    }

    private void setHeaders(ServerWebExchange exchange, RateLimitDecision d) {
        var h = exchange.getResponse().getHeaders();
        h.set("X-RateLimit-Limit", Long.toString(d.limit()));
        h.set("X-RateLimit-Remaining", Long.toString(d.remaining()));
        h.set("X-RateLimit-Reset", Long.toString(Instant.now().getEpochSecond() + d.resetAfterSeconds()));   // epoch seconds (GitHub style)
        h.set("RateLimit-Limit", Long.toString(d.limit()));                                                   // IETF draft headers
        h.set("RateLimit-Remaining", Long.toString(d.remaining()));
        h.set("RateLimit-Reset", Long.toString(d.resetAfterSeconds()));                                       // delta-seconds
    }

    private Mono<Void> tooManyRequests(ServerWebExchange exchange, RateLimitDecision d) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Retry-After", Long.toString(d.retryAfterSeconds()));
        headers.put("X-RateLimit-Limit", Long.toString(d.limit()));
        headers.put("X-RateLimit-Remaining", "0");
        headers.put("X-RateLimit-Reset", Long.toString(Instant.now().getEpochSecond() + d.resetAfterSeconds()));
        headers.put("RateLimit-Limit", Long.toString(d.limit()));
        headers.put("RateLimit-Remaining", "0");
        headers.put("RateLimit-Reset", Long.toString(d.resetAfterSeconds()));
        return ErrorResponses.write(exchange, mapper, HttpStatus.TOO_MANY_REQUESTS, RATE_LIMITED_MESSAGE,
                Map.of("retryAfterSeconds", d.retryAfterSeconds()), headers);
    }

    /** Fail-closed: the limiter could not decide. 503 (not 429): the client did nothing wrong. */
    private Mono<Void> unavailable(ServerWebExchange exchange, GuardedDecision g) {
        return ErrorResponses.write(exchange, mapper, HttpStatus.SERVICE_UNAVAILABLE, "Rate limiter unavailable, request refused for safety",
                Map.of("retryAfterSeconds", g.decision().retryAfterSeconds()),
                Map.of("Retry-After", Long.toString(g.decision().retryAfterSeconds()), "X-RateLimit-Status", "degraded"));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }
}
