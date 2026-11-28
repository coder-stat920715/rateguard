package com.rateguard.apigateway.events;

import com.rateguard.apigateway.policy.PolicyLoader;
import com.rateguard.common.event.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Every gateway instance must see every policy change, so each one uses its OWN consumer group (random per start):
 * with a shared group, Kafka would deliver a message to only one instance and the others would stay stale
 * until the next poll.
 */
@Component
@ConditionalOnProperty(name = "rateguard.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class PolicyUpdateListener {

    private static final Logger log = LoggerFactory.getLogger(PolicyUpdateListener.class);
    private final ObjectProvider<PolicyLoader> loader;

    public PolicyUpdateListener(ObjectProvider<PolicyLoader> loader) {
        this.loader = loader;
    }

    @KafkaListener(topics = Topics.POLICY_UPDATES, groupId = "gateway-${random.uuid}")
    public void onPolicyUpdated(String message) {
        log.info("Policy update notification received, refreshing");
        PolicyLoader l = loader.getIfAvailable();
        if (l != null) {
            l.refreshNow().subscribe();
        }
    }
}
