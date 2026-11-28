package com.rateguard.apigateway.policy;

import com.rateguard.apigateway.config.GatewayProperties;
import com.rateguard.common.policy.PolicySnapshotDto;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * Keeps the {@link PolicyCache} current. Two triggers: a Kafka "policy updated" message (fast path, see
 * PolicyUpdateListener) and a periodic poll of a cheap version check (safety net, so a lost message heals within seconds).
 * If the config service is unreachable the last good snapshot (or the built-in defaults) keeps being enforced.
 */
@Component
@ConditionalOnProperty(name = "rateguard.policy.loader.enabled", havingValue = "true", matchIfMissing = true)
public class PolicyLoader {

    private static final Logger log = LoggerFactory.getLogger(PolicyLoader.class);

    private final WebClient client;
    private final PolicyCache cache;
    private final MeterRegistry meters;
    private final String token;
    private final AtomicLong lastWarn = new AtomicLong(0);

    public PolicyLoader(WebClient.Builder builder, GatewayProperties props, PolicyCache cache, MeterRegistry meters) {
        this.client = builder.baseUrl(props.configServiceUri()).build();
        this.cache = cache;
        this.meters = meters;
        this.token = props.internalToken() == null ? "" : props.internalToken();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void loadAtStartup() {
        refreshNow().subscribe();
    }

    @Scheduled(fixedDelayString = "${rateguard.gateway.policy-refresh-millis:5000}", initialDelayString = "${rateguard.gateway.policy-refresh-millis:5000}")
    public void poll() {
        refreshNow().subscribe();
    }

    public Mono<Void> refreshNow() {
        long since = cache.current().version();
        return client.get()
                .uri(uri -> uri.path("/internal/policies").queryParam("sinceVersion", since).build())
                .header("X-Internal-Token", token)
                .exchangeToMono(response -> {
                    if (response.statusCode().value() == 204) {
                        return response.releaseBody().thenReturn("unchanged");
                    }
                    if (response.statusCode().is2xxSuccessful()) {
                        return response.bodyToMono(PolicySnapshotDto.class)
                                .map(dto -> cache.replace(dto) ? "updated" : "stale");
                    }
                    return response.releaseBody().then(Mono.error(new IllegalStateException("config service answered " + response.statusCode())));
                })
                .timeout(Duration.ofSeconds(3))
                .doOnNext(outcome -> meters.counter("rateguard.policy.load", "outcome", outcome).increment())
                .onErrorResume(error -> {
                    boolean invalid = error instanceof IllegalArgumentException;
                    meters.counter("rateguard.policy.load", "outcome", invalid ? "invalid" : "error").increment();
                    long now = System.currentTimeMillis();
                    long last = lastWarn.get();
                    if (now - last > 30_000 && lastWarn.compareAndSet(last, now)) {
                        log.warn("Policy refresh failed ({}); keeping version {}: {}", invalid ? "invalid snapshot" : "unreachable",
                                cache.current().version(), error.toString());
                    }
                    return Mono.empty();
                })
                .then();
    }
}
