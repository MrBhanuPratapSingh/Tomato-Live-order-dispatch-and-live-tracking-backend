package com.tomatolive.modules.tracking.event;

import com.tomatolive.modules.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * In-process event signaling that an order's lifecycle status changed.
 * Consumers should listen using
 * {@code @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)}
 * so notifications are delivered only after the database transaction commits.
 */
public record OrderStatusChangedEvent(
        UUID orderId,
        OrderStatus status,
        Instant updatedAt
) {
}
