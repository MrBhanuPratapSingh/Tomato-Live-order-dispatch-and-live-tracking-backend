package com.tomatolive.modules.rider.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Response returned after storing a rider's current GPS coordinates in Redis.
 */
public record RiderLocationResponse(
        UUID riderId,
        double latitude,
        double longitude,
        Instant lastUpdatedAt,
        boolean online
) {
}
