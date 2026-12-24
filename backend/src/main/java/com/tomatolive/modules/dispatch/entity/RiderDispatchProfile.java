package com.tomatolive.modules.dispatch.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Tracks a rider's active order count and maximum concurrent capacity in PostgreSQL.
 * Capacity invariants are enforced both via atomic SQL updates and a CHECK constraint.
 */
@Entity
@Table(name = "rider_dispatch_profiles")
public class RiderDispatchProfile {

    @Id
    @Column(name = "rider_id", nullable = false, updatable = false)
    private UUID riderId;

    @Column(name = "max_capacity", nullable = false)
    private int maxCapacity;

    @Column(name = "active_order_count", nullable = false)
    private int activeOrderCount;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public RiderDispatchProfile() {
    }

    public RiderDispatchProfile(UUID riderId, int maxCapacity, int activeOrderCount) {
        this.riderId = riderId;
        this.maxCapacity = maxCapacity;
        this.activeOrderCount = activeOrderCount;
    }

    @PrePersist
    @PreUpdate
    protected void touch() {
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    public boolean hasAvailableCapacity() {
        return activeOrderCount < maxCapacity;
    }

    public UUID getRiderId() {
        return riderId;
    }

    public void setRiderId(UUID riderId) {
        this.riderId = riderId;
    }

    public int getMaxCapacity() {
        return maxCapacity;
    }

    public void setMaxCapacity(int maxCapacity) {
        this.maxCapacity = maxCapacity;
    }

    public int getActiveOrderCount() {
        return activeOrderCount;
    }

    public void setActiveOrderCount(int activeOrderCount) {
        this.activeOrderCount = activeOrderCount;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
