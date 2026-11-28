package com.rateguard.apigateway.config;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import java.time.Duration;

/**
 * Failure-friendly Lettuce settings. The important one is REJECT_COMMANDS: by default Lettuce QUEUES commands while the
 * connection is down, so an outage turns into a growing backlog and huge latency instead of fast, handled errors.
 */
public final class RedisClientOptions {

    private RedisClientOptions() {
    }

    public static ClientOptions create(Duration connectTimeout) {
        return ClientOptions.builder()
                .autoReconnect(true)
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .pingBeforeActivateConnection(true)
                .socketOptions(SocketOptions.builder().connectTimeout(connectTimeout).keepAlive(true).build())
                .timeoutOptions(TimeoutOptions.enabled())   // uses the command timeout (spring.data.redis.timeout)
                .build();
    }
}
