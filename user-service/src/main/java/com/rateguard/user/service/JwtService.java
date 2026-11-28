package com.rateguard.user.service;

import com.nimbusds.jose.jwk.RSAKey;
import com.rateguard.user.config.JwtProperties;
import com.rateguard.user.domain.User;
import com.rateguard.user.dto.TokenResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Issues short-lived RS256 access tokens. Claims: sub (user id), tenant, plan, roles. */
@Service
public class JwtService {

    private final JwtEncoder encoder;
    private final JwtProperties props;
    private final Clock clock;
    private final String keyId;

    public JwtService(JwtEncoder encoder, JwtProperties props, Clock clock, RSAKey rsaKey) {
        this.encoder = encoder;
        this.props = props;
        this.clock = clock;
        this.keyId = rsaKey.getKeyID();
    }

    public TokenResponse issue(User user) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.issuer())
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(now.plus(props.ttl()))
                .id(UUID.randomUUID().toString())
                .claim("tenant", user.getTenantId())
                .claim("plan", user.getPlan().name())
                .claim("roles", List.of(user.getRole().name()))
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new TokenResponse(token, "Bearer", props.ttl().toSeconds());
    }
}
