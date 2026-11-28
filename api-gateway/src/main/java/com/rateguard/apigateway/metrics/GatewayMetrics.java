package com.rateguard.apigateway.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Every tag value comes from a small fixed set (api names, three plans, algorithm enum, four outcomes), so metric
 * cardinality is bounded and no user id, IP or e-mail ever becomes a label.
 */
@Component
public class GatewayMetrics {

    private static final Set<String> PLANS = Set.of("BASIC", "PREMIUM", "ENTERPRISE");
    private final MeterRegistry meters;

    public GatewayMetrics(MeterRegistry meters) {
        this.meters = meters;
    }

    public static String planTag(String plan) {
        if (plan == null) {
            return "anonymous";
        }
        String upper = plan.toUpperCase(Locale.ROOT);
        return PLANS.contains(upper) ? upper.toLowerCase(Locale.ROOT) : "unknown";
    }

    /** @param outcome allowed | rejected | degraded_open | degraded_closed */
    public void request(String api, String plan, String algorithm, String outcome) {
        meters.counter("rateguard.requests", "api", api, "plan", planTag(plan), "algorithm", algorithm, "outcome", outcome).increment();
        if (outcome.equals("rejected")) {
            meters.counter("rateguard.http.429", "api", api).increment();
        }
    }

    public void limiterDuration(String api, long nanos) {
        Timer.builder("rateguard.limiter.duration").tag("api", api).publishPercentileHistogram().register(meters)
                .record(nanos, TimeUnit.NANOSECONDS);
    }
}
