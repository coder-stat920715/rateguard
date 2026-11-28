package com.rateguard.apigateway.ratelimit;

import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisException;
import java.net.ConnectException;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;

final class FailureClassifier {

    private FailureClassifier() {
    }

    /** Looks through wrapper exceptions (CompletionException, Spring translations) for the real reason. */
    static RedisFailureCause classify(Throwable error) {
        for (Throwable c = error; c != null; c = next(c)) {
            if (c instanceof CallNotPermittedException) {
                return RedisFailureCause.CIRCUIT_OPEN;
            }
            if (c instanceof BulkheadFullException) {
                return RedisFailureCause.BULKHEAD_FULL;
            }
            if (c instanceof TimeoutException || c instanceof RedisCommandTimeoutException || c instanceof QueryTimeoutException) {
                return RedisFailureCause.TIMEOUT;
            }
            if (c instanceof ConnectException || c instanceof ClosedChannelException
                    || c instanceof RedisConnectionFailureException || c instanceof RedisConnectionException) {
                return RedisFailureCause.CONNECTION;
            }
        }
        // Second pass: only if nothing more specific was found anywhere in the chain.
        for (Throwable c = error; c != null; c = next(c)) {
            if (c instanceof RedisSystemException || c instanceof RedisException) {
                return RedisFailureCause.SCRIPT_ERROR;
            }
        }
        return RedisFailureCause.UNKNOWN;
    }

    static Throwable root(Throwable error) {
        Throwable c = error;
        while ((c instanceof java.util.concurrent.CompletionException || c instanceof java.util.concurrent.ExecutionException)
                && c.getCause() != null) {
            c = c.getCause();
        }
        return c;
    }

    private static Throwable next(Throwable t) {
        return t.getCause() == t ? null : t.getCause();
    }
}
