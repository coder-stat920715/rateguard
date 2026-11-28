package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.apigateway.config.GatewayProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClientIpResolverTest {

    static ClientIpResolver resolver(String... proxies) {
        return new ClientIpResolver(new GatewayProperties(null, null, null, null, null, null, null, null, List.of(proxies)));
    }

    @Test
    void forwardedForIsIgnoredWhenThePeerIsNotATrustedProxy() {
        assertThat(resolver("10.0.0.0/8").resolve("203.0.113.9", "1.1.1.1")).isEqualTo("203.0.113.9");
        assertThat(resolver().resolve("10.1.1.1", "1.1.1.1")).isEqualTo("10.1.1.1");
    }

    @Test
    void trustedProxyLetsUsReadTheRightmostUntrustedHop() {
        var r = resolver("10.0.0.0/8");
        assertThat(r.resolve("10.0.0.5", "198.51.100.7")).isEqualTo("198.51.100.7");
        // client-supplied fake entry on the left is ignored; the real client is what the trusted proxy appended
        assertThat(r.resolve("10.0.0.5", "6.6.6.6, 198.51.100.7, 10.0.0.9")).isEqualTo("198.51.100.7");
    }

    @Test
    void garbageHeaderFallsBackToThePeerAddress() {
        assertThat(resolver("10.0.0.0/8").resolve("10.0.0.5", "not-an-ip; DROP TABLE")).isEqualTo("10.0.0.5");
    }
}
