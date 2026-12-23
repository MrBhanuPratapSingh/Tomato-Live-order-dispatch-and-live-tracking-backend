package com.tomatolive.modules.tracking.event;

import java.time.Instant;
import java.util.UUID;

/**
 * In-process event signaling that a rider accepted an offer and was assigned to an order.
 * Consumers should listen using
 * {@code @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)}
 * so notifications are delivered only after the database transaction commits.
 */
public record OrderRiderAssignedEvent(
        UUID orderId,
        UUID riderId,
        Instant assignedAt
) {
}
