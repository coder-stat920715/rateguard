package com.rateguard.apigateway.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("rateguard.gateway")
public record GatewayProperties(
        String jwksUri,
        String issuer,
        String userServiceUri,
        String orderServiceUri,
        String paymentServiceUri,
        String configServiceUri,
        String monitoringServiceUri,
        String internalToken,
        List<String> trustedProxies) {
}
