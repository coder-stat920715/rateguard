package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.lettuce.core.RedisCommandExecutionException;
import java.net.ConnectException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;

class FailureClassifierTest {

    @Test
    void classifiesTheCommonRedisFailures() {
        assertThat(FailureClassifier.classify(new TimeoutException())).isEqualTo(RedisFailureCause.TIMEOUT);
        assertThat(FailureClassifier.classify(new RedisConnectionFailureException("down"))).isEqualTo(RedisFailureCause.CONNECTION);
        assertThat(FailureClassifier.classify(new ConnectException("refused"))).isEqualTo(RedisFailureCause.CONNECTION);
        assertThat(FailureClassifier.classify(CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("x"))))
                .isEqualTo(RedisFailureCause.CIRCUIT_OPEN);
        assertThat(FailureClassifier.classify(BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("x"))))
                .isEqualTo(RedisFailureCause.BULKHEAD_FULL);
        assertThat(FailureClassifier.classify(new RedisSystemException("boom", new RedisCommandExecutionException("ERR script"))))
                .isEqualTo(RedisFailureCause.SCRIPT_ERROR);
        assertThat(FailureClassifier.classify(new IllegalStateException("?"))).isEqualTo(RedisFailureCause.UNKNOWN);
    }

    @Test
    void looksThroughWrapperExceptions() {
        Throwable wrapped = new CompletionException(new RedisSystemException("x", new TimeoutException()));
        assertThat(FailureClassifier.classify(wrapped)).isEqualTo(RedisFailureCause.TIMEOUT);
        assertThat(FailureClassifier.root(wrapped)).isInstanceOf(RedisSystemException.class);
    }
}
