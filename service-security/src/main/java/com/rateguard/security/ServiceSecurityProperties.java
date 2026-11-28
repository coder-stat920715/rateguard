package com.rateguard.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param jwksUri       user-service JWKS endpoint; the signing key is fetched lazily and cached
 * @param issuer        expected JWT issuer
 * @param internalToken shared secret for service-to-service calls to /internal/** (never routed by the gateway)
 */
@ConfigurationProperties("rateguard.security")
public record ServiceSecurityProperties(String jwksUri, String issuer, String internalToken) {
    public String issuerOrDefault() {
        return issuer == null || issuer.isBlank() ? "rateguard-user-service" : issuer;
    }
}
