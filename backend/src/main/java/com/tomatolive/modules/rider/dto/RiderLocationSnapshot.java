package com.tomatolive.modules.rider.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Snapshot of an online rider's latest GPS coordinates retrieved from Redis GEO.
 */
public record RiderLocationSnapshot(
        UUID riderId,
        double latitude,
        double longitude,
        Instant lastUpdatedAt
) {
}
