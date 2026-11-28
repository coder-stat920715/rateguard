package com.rateguard.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payments")
public class Payment {

    @Id
    private UUID id;
    @Column(name = "user_id", nullable = false)
    private String userId;
    @Column(name = "tenant_id", nullable = false)
    private String tenantId;
    @Column(name = "order_id")
    private UUID orderId;
    @Column(name = "amount_cents", nullable = false)
    private long amountCents;
    @Column(nullable = false, columnDefinition = "char(3)")
    private String currency;
    @Column(name = "idempotency_key", nullable = false)
    private String idempotencyKey;
    @Column(nullable = false)
    private String status;
    @Column(name = "decline_reason")
    private String declineReason;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Payment() {
    }

    public Payment(String userId, String tenantId, UUID orderId, long amountCents, String currency, String idempotencyKey,
                   String status, String declineReason, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.tenantId = tenantId;
        this.orderId = orderId;
        this.amountCents = amountCents;
        this.currency = currency;
        this.idempotencyKey = idempotencyKey;
        this.status = status;
        this.declineReason = declineReason;
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public String getUserId() { return userId; }
    public UUID getOrderId() { return orderId; }
    public long getAmountCents() { return amountCents; }
    public String getCurrency() { return currency; }
    public String getStatus() { return status; }
    public String getDeclineReason() { return declineReason; }
    public Instant getCreatedAt() { return createdAt; }
}
