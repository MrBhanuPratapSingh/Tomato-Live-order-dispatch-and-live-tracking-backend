package com.tomatolive.modules.tracking.dto;

/**
 * Immutable geographic coordinate pair (latitude, longitude).
 */
public record LocationPointDto(
        double latitude,
        double longitude
) {
}
