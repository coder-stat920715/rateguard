package com.rateguard.apigateway.config;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Explicit allow-list of public paths. Anything not listed here (including /actuator and the JWKS endpoint)
 * is not reachable through the gateway.
 */
@Configuration
public class RoutesConfig {

    @Bean
    RouteLocator routes(RouteLocatorBuilder builder, GatewayProperties p) {
        return builder.routes()
                .route("user-service", r -> r
                        .path("/auth/**", "/users/**", "/admin/users/**")
                        .uri(p.userServiceUri()))
                .route("order-service", r -> r
                        .path("/api/orders/**")
                        .uri(p.orderServiceUri()))
                .route("payment-service", r -> r
                        .path("/api/payments/**")
                        .uri(p.paymentServiceUri()))
                .route("rate-limit-config-service", r -> r
                        .path("/admin/rate-limits/**", "/admin/plans/**")
                        .uri(p.configServiceUri()))
                .route("monitoring-service", r -> r
                        .path("/admin/stats/**")
                        .uri(p.monitoringServiceUri()))
                .build();
    }
}
