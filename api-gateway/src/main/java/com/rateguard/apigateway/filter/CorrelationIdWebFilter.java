package com.rateguard.apigateway.filter;

import com.rateguard.common.web.TrustedHeaders;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Runs before Spring Security (order -100) so even 401/403 responses carry a correlation id.
 * A client-supplied id is accepted only if it is a short, safe token; otherwise a new UUID is generated
 * (prevents log injection and unbounded header values).
 */
@Component
@Order(-200)
public class CorrelationIdWebFilter implements WebFilter {

    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9-]{8,64}$");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(TrustedHeaders.CORRELATION_ID);
        String id = incoming != null && SAFE.matcher(incoming).matches() ? incoming : UUID.randomUUID().toString();
        ServerHttpRequest request = exchange.getRequest().mutate().header(TrustedHeaders.CORRELATION_ID, id).build();
        exchange.getResponse().getHeaders().set(TrustedHeaders.CORRELATION_ID, id);
        return chain.filter(exchange.mutate().request(request).build());
    }
}
