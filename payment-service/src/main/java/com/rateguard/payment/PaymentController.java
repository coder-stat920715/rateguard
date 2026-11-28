package com.rateguard.payment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    public record PaymentRequest(UUID orderId, @Positive long amountCents,
                                 @Pattern(regexp = "[A-Z]{3}", message = "currency must be a 3-letter ISO code") String currency) {
    }

    public record PaymentResponse(UUID id, UUID orderId, long amountCents, String currency, String status, String declineReason, Instant createdAt) {
        static PaymentResponse from(Payment p) {
            return new PaymentResponse(p.getId(), p.getOrderId(), p.getAmountCents(), p.getCurrency(), p.getStatus(), p.getDeclineReason(), p.getCreatedAt());
        }
    }

    private final PaymentProcessor processor;
    private final PaymentRepository payments;

    public PaymentController(PaymentProcessor processor, PaymentRepository payments) {
        this.processor = processor;
        this.payments = payments;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> pay(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                               @Valid @RequestBody PaymentRequest request, @AuthenticationPrincipal Jwt jwt) {
        if (!idempotencyKey.matches("[A-Za-z0-9_-]{8,64}")) {
            throw new IllegalArgumentException("Idempotency-Key must be 8-64 characters: letters, digits, '-' or '_'");
        }
        String tenant = jwt.getClaimAsString("tenant") == null ? "default" : jwt.getClaimAsString("tenant");
        var outcome = processor.process(jwt.getSubject(), tenant, idempotencyKey, request.orderId(), request.amountCents(), request.currency());
        return ResponseEntity.status(outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(PaymentResponse.from(outcome.payment()));
    }

    @GetMapping("/{id}")
    public PaymentResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return payments.findByIdAndUserId(id, jwt.getSubject()).map(PaymentResponse::from)
                .orElseThrow(() -> new NoSuchElementException("payment " + id));
    }
}
