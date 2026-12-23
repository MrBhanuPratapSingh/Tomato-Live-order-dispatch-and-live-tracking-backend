package com.tomatolive.modules.tracking.dto;

import java.time.Instant;

/**
 * Live GPS coordinates of an online assigned rider.
 */
public record RiderCoordinateDto(
        double latitude,
        double longitude,
        Instant lastUpdatedAt
) {
}
