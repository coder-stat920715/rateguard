package com.rateguard.apigateway.config;

import java.time.Duration;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RedisClientConfig {

    @Bean
    LettuceClientConfigurationBuilderCustomizer lettuceFailureSettings() {
        return builder -> builder.clientOptions(RedisClientOptions.create(Duration.ofMillis(500)));
    }
}
