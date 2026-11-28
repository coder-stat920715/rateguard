package com.rateguard.payment;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);

    Optional<Payment> findByIdAndUserId(UUID id, String userId);
}
