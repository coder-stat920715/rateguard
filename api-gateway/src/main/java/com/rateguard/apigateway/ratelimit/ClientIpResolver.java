package com.rateguard.apigateway.ratelimit;

import com.rateguard.apigateway.config.GatewayProperties;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;

/**
 * Per-IP limits are only as good as the IP. X-Forwarded-For is attacker-controlled, so it is honoured ONLY when the
 * direct peer is a configured trusted proxy; then the right-most address that is not itself a trusted proxy is used.
 */
@Component
public class ClientIpResolver {

    private static final Pattern IP_CHARS = Pattern.compile("^[0-9a-fA-F:.]{2,45}$");
    private final List<CidrMatcher> trusted;

    public ClientIpResolver(GatewayProperties props) {
        List<String> cidrs = props.trustedProxies() == null ? List.of() : props.trustedProxies();
        this.trusted = cidrs.stream().map(String::trim).filter(s -> !s.isEmpty()).map(CidrMatcher::new).toList();
    }

    public String resolve(ServerHttpRequest request) {
        String remote = request.getRemoteAddress() == null || request.getRemoteAddress().getAddress() == null
                ? "unknown" : stripScope(request.getRemoteAddress().getAddress().getHostAddress());
        return resolve(remote, request.getHeaders().getFirst("X-Forwarded-For"));
    }

    String resolve(String remote, String forwardedFor) {
        if (forwardedFor == null || !isTrusted(remote)) {
            return remote;
        }
        String[] hops = forwardedFor.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = stripScope(hops[i].trim());
            if (!IP_CHARS.matcher(hop).matches()) {
                return remote;   // garbage in the header: do not trust any of it
            }
            if (!isTrusted(hop)) {
                return hop;
            }
        }
        return remote;
    }

    private boolean isTrusted(String address) {
        for (CidrMatcher matcher : trusted) {
            if (matcher.matches(address)) {
                return true;
            }
        }
        return false;
    }

    private static String stripScope(String address) {
        int i = address.indexOf('%');
        return i < 0 ? address : address.substring(0, i);
    }

    private static final class CidrMatcher {
        private final byte[] networkAddress;
        private final int prefixLength;

        CidrMatcher(String cidr) {
            String[] parts = cidr.split("/", 2);
            try {
                InetAddress addr = InetAddress.getByName(parts[0]);
                this.networkAddress = addr.getAddress();
                int maxPrefix = networkAddress.length * 8;
                this.prefixLength = parts.length == 2 ? Integer.parseInt(parts[1]) : maxPrefix;
                if (this.prefixLength < 0 || this.prefixLength > maxPrefix) {
                    throw new IllegalArgumentException("Invalid prefix length in CIDR: " + cidr);
                }
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("Invalid IP/CIDR: " + cidr, e);
            }
        }

        boolean matches(String ipAddress) {
            if (ipAddress == null || ipAddress.isBlank() || "unknown".equals(ipAddress)) {
                return false;
            }
            try {
                byte[] target = InetAddress.getByName(ipAddress).getAddress();
                if (target.length != networkAddress.length) {
                    return false;
                }
                int fullBytes = prefixLength / 8;
                int remainingBits = prefixLength % 8;
                for (int i = 0; i < fullBytes; i++) {
                    if (target[i] != networkAddress[i]) {
                        return false;
                    }
                }
                if (remainingBits > 0) {
                    int mask = 0xFF << (8 - remainingBits);
                    return (target[fullBytes] & mask) == (networkAddress[fullBytes] & mask);
                }
                return true;
            } catch (UnknownHostException e) {
                return false;
            }
        }
    }
}