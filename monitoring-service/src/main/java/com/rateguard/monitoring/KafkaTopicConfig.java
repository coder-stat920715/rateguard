package com.rateguard.monitoring;

import com.rateguard.common.event.Topics;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.apache.kafka.clients.admin.NewTopic;

@Configuration
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaTopicConfig {

    @Bean
    NewTopic trafficTopic() {
        return TopicBuilder.name(Topics.TRAFFIC).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic alertsTopic() {
        return TopicBuilder.name(Topics.ALERTS).partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic policyUpdatesTopic() {
        return TopicBuilder.name(Topics.POLICY_UPDATES).partitions(1).replicas(1).build();
    }
}
