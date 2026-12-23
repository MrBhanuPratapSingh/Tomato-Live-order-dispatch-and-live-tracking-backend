package com.tomatolive.modules.order.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Response returned when a dispatch retry event is accepted for asynchronous processing.
 */
public record RedispatchResponse(
        UUID orderId,
        UUID restaurantId,
        String dispatchStatus,
        String message,
        Instant requestedAt
) {
}
