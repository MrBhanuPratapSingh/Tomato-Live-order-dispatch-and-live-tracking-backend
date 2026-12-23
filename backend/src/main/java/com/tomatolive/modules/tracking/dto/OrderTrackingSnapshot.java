package com.tomatolive.modules.tracking.dto;

import com.tomatolive.modules.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Complete live tracking state for a single order.
 * Contains no customer PII, rider email, passwords, or JWT data.
 */
public record OrderTrackingSnapshot(
        UUID orderId,
        OrderStatus status,
        UUID assignedRiderId,
        boolean riderOnline,
        RiderCoordinateDto riderLocation,
        LocationPointDto restaurantLocation,
        LocationPointDto deliveryLocation,
        EtaInfoDto eta,
        Instant updatedAt,
        Instant emittedAt,
        long sequence
) {
}
