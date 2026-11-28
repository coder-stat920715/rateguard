package com.rateguard.apigateway.filter;

import com.rateguard.common.web.TrustedHeaders;
import java.util.List;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Identity propagation. ALWAYS removes client-supplied X-User-Id / X-Tenant-Id / X-User-Plan / X-User-Roles,
 * then sets them from the verified JWT (if the request is authenticated). A client can therefore never
 * impersonate another user or plan by sending these headers.
 */
@Component
public class IdentityHeadersFilter implements GlobalFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(a -> a instanceof JwtAuthenticationToken)
                .map(a -> (Authentication) a)
                .map(a -> ((JwtAuthenticationToken) a).getToken())
                .map(java.util.Optional::of)
                .defaultIfEmpty(java.util.Optional.empty())
                .flatMap(jwt -> chain.filter(exchange.mutate().request(sanitise(exchange.getRequest(), jwt.orElse(null))).build()));
    }

    private ServerHttpRequest sanitise(ServerHttpRequest request, Jwt jwt) {
        return request.mutate().headers(h -> {
            h.remove(TrustedHeaders.USER_ID);
            h.remove(TrustedHeaders.TENANT_ID);
            h.remove(TrustedHeaders.USER_PLAN);
            h.remove(TrustedHeaders.USER_ROLES);
            if (jwt != null) {
                h.set(TrustedHeaders.USER_ID, jwt.getSubject());
                putIfPresent(h, TrustedHeaders.TENANT_ID, jwt.getClaimAsString("tenant"));
                putIfPresent(h, TrustedHeaders.USER_PLAN, jwt.getClaimAsString("plan"));
                List<String> roles = jwt.getClaimAsStringList("roles");
                if (roles != null && !roles.isEmpty()) {
                    h.set(TrustedHeaders.USER_ROLES, String.join(",", roles));
                }
            }
        }).build();
    }

    private static void putIfPresent(org.springframework.http.HttpHeaders h, String name, String value) {
        if (value != null && !value.isBlank()) {
            h.set(name, value);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
