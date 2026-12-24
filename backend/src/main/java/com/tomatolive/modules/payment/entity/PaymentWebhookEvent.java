package com.tomatolive.modules.payment.entity;

import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Persists received payment webhook event IDs to guarantee idempotent processing
 * even under concurrent retries.
 */
@Entity
@Table(
        name = "payment_webhook_events",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_payment_webhook_events_event_id", columnNames = {"event_id"})
        },
        indexes = {
                @Index(name = "idx_payment_webhook_events_order_id", columnList = "order_id"),
                @Index(name = "idx_payment_webhook_events_status", columnList = "processing_status"),
                @Index(name = "idx_payment_webhook_events_received_at", columnList = "received_at")
        }
)
public class PaymentWebhookEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "event_id", nullable = false, updatable = false, length = 128)
    private String eventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    private String eventType;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "amount", precision = 12, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", nullable = false, length = 32)
    private WebhookProcessingStatus processingStatus;

    @Column(name = "received_at", nullable = false, updatable = false)
    private LocalDateTime receivedAt;

    @Column(name = "processed_at")
    private LocalDateTime processedAt;

    public PaymentWebhookEvent() {
    }

    public PaymentWebhookEvent(
            String eventId,
            String eventType,
            UUID orderId,
            BigDecimal amount,
            WebhookProcessingStatus processingStatus,
            LocalDateTime receivedAt,
            LocalDateTime processedAt
    ) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.orderId = orderId;
        this.amount = amount;
        this.processingStatus = processingStatus;
        this.receivedAt = receivedAt;
        this.processedAt = processedAt;
    }

    @PrePersist
    protected void onCreate() {
        if (this.processingStatus == null) {
            this.processingStatus = WebhookProcessingStatus.RECEIVED;
        }
        if (this.receivedAt == null) {
            this.receivedAt = LocalDateTime.now(ZoneOffset.UTC);
        }
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public void setEventType(String eventType) {
        this.eventType = eventType;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public void setOrderId(UUID orderId) {
        this.orderId = orderId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public WebhookProcessingStatus getProcessingStatus() {
        return processingStatus;
    }

    public void setProcessingStatus(WebhookProcessingStatus processingStatus) {
        this.processingStatus = processingStatus;
    }

    public LocalDateTime getReceivedAt() {
        return receivedAt;
    }

    public void setReceivedAt(LocalDateTime receivedAt) {
        this.receivedAt = receivedAt;
    }

    public LocalDateTime getProcessedAt() {
        return processedAt;
    }

    public void setProcessedAt(LocalDateTime processedAt) {
        this.processedAt = processedAt;
    }
}
