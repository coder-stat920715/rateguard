package com.rateguard.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.rateguard.user.config.JwtProperties;
import com.rateguard.user.domain.Plan;
import com.rateguard.user.domain.Role;
import com.rateguard.user.domain.User;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

class JwtServiceTest {

    static RSAKey rsaKey;
    static NimbusJwtDecoder decoder;
    static final JwtProperties PROPS = new JwtProperties("test-issuer", Duration.ofMinutes(5), null, true);

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        rsaKey = new RSAKey.Builder((RSAPublicKey) kp.getPublic()).privateKey(kp.getPrivate())
                .keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyIDFromThumbprint().build();
        decoder = NimbusJwtDecoder.withPublicKey(rsaKey.toRSAPublicKey()).signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("test-issuer"));
    }

    private JwtService service(Clock clock) {
        return new JwtService(new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey))), PROPS, clock, rsaKey);
    }

    private User user() {
        return new User("acme", "a@b.com", "hash", Role.USER, Plan.PREMIUM, Instant.now());
    }

    @Test
    void issuedTokenCarriesIdentityTenantPlanAndRoles() {
        User u = user();
        String token = service(Clock.systemUTC()).issue(u).accessToken();
        Jwt jwt = decoder.decode(token);
        assertThat(jwt.getSubject()).isEqualTo(u.getId().toString());
        assertThat(jwt.getClaimAsString("tenant")).isEqualTo("acme");
        assertThat(jwt.getClaimAsString("plan")).isEqualTo("PREMIUM");
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("USER");
        assertThat(jwt.getHeaders()).containsEntry("alg", "RS256").containsKey("kid");
    }

    @Test
    void tamperedPayloadIsRejected() {
        String[] parts = service(Clock.systemUTC()).issue(user()).accessToken().split("\\.");
        String forged = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"someone-else\",\"iss\":\"test-issuer\",\"plan\":\"ENTERPRISE\",\"roles\":[\"ADMIN\"],\"exp\":"
                        + (Instant.now().getEpochSecond() + 600) + "}").getBytes(StandardCharsets.UTF_8));
        String token = parts[0] + "." + forged + "." + parts[2];
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(BadJwtException.class);
    }

    @Test
    void expiredTokenIsRejected() {
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(1)), ZoneOffset.UTC);
        String token = service(past).issue(user()).accessToken();
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(BadJwtException.class);
    }

    @Test
    void tokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair other = g.generateKeyPair();
        RSAKey otherKey = new RSAKey.Builder((RSAPublicKey) other.getPublic()).privateKey(other.getPrivate())
                .keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyIDFromThumbprint().build();
        JwtService attacker = new JwtService(new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(otherKey))),
                PROPS, Clock.systemUTC(), otherKey);
        String token = attacker.issue(user()).accessToken();
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(BadJwtException.class);
    }
}
