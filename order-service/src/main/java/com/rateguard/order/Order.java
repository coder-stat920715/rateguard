package com.rateguard.order;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    private UUID id;
    @Column(name = "user_id", nullable = false)
    private String userId;
    @Column(name = "tenant_id", nullable = false)
    private String tenantId;
    @Column(nullable = false)
    private String description;
    @Column(name = "amount_cents", nullable = false)
    private long amountCents;
    @Column(nullable = false, columnDefinition = "char(3)")
    private String currency;
    @Column(nullable = false)
    private String status;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Order() {
    }

    public Order(String userId, String tenantId, String description, long amountCents, String currency, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.tenantId = tenantId;
        this.description = description;
        this.amountCents = amountCents;
        this.currency = currency;
        this.status = "CREATED";
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public String getUserId() { return userId; }
    public String getDescription() { return description; }
    public long getAmountCents() { return amountCents; }
    public String getCurrency() { return currency; }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
