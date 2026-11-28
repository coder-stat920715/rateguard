package com.rateguard.user.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.core.io.Resource;

@ConfigurationProperties("rateguard.jwt")
public record JwtProperties(
        @DefaultValue("rateguard-user-service") String issuer,
        @DefaultValue("15m") Duration ttl,
        Resource privateKeyLocation,
        @DefaultValue("false") boolean allowEphemeralKey) {
}
