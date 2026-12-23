package com.tomatolive.modules.dispatch.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Asynchronous event published to RabbitMQ when an order reaches READY
 * or needs dispatch fallback after an offer is rejected or expired.
 */
public record OrderReadyEvent(
        UUID orderId,
        UUID restaurantId,
        double latitude,
        double longitude,
        Instant occurredAt
) {
}
