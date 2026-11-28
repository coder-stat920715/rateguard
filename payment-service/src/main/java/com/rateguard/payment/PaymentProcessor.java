package com.rateguard.payment;

import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Payment SIMULATION: no money moves. Approves unless the amount exceeds a configured single-payment limit.
 * Idempotent per (user, Idempotency-Key): a retry returns the original result instead of charging twice, which is
 * what makes it safe for clients to retry after a 429 or a timeout.
 */
@Service
public class PaymentProcessor {

    public record Outcome(Payment payment, boolean replayed) {
    }

    private final PaymentRepository payments;
    private final Clock clock;
    private final long latencyMs;
    private final long limitCents;

    public PaymentProcessor(PaymentRepository payments, Clock clock,
                            @Value("${payment.simulated-latency-ms:20}") long latencyMs,
                            @Value("${payment.single-payment-limit-cents:1000000}") long limitCents) {
        this.payments = payments;
        this.clock = clock;
        this.latencyMs = latencyMs;
        this.limitCents = limitCents;
    }

    public Outcome process(String userId, String tenant, String idempotencyKey, UUID orderId, long amountCents, String currency) {
        var existing = payments.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            return new Outcome(existing.get(), true);
        }
        simulateGatewayLatency();
        boolean declined = amountCents > limitCents;
        Payment payment = new Payment(userId, tenant, orderId, amountCents, currency, idempotencyKey,
                declined ? "DECLINED" : "APPROVED", declined ? "amount exceeds single-payment limit" : null, clock.instant());
        try {
            return new Outcome(payments.saveAndFlush(payment), false);
        } catch (DataIntegrityViolationException concurrentRetry) {
            return new Outcome(payments.findByUserIdAndIdempotencyKey(userId, idempotencyKey).orElseThrow(), true);
        }
    }

    private void simulateGatewayLatency() {
        if (latencyMs > 0) {
            try {
                Thread.sleep(latencyMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
