package com.tomatolive.modules.support.dto;

import java.util.List;

/**
 * Read-only availability summary of nearby online riders around a restaurant pickup origin.
 * Exposes only a count — never individual rider UUIDs or GPS coordinates.
 */
public record NearbyRiderAvailability(
        boolean checked,
        Integer onlineRiderCount,
        double searchRadiusKm,
        int maxCandidates,
        List<String> evidence
) {
    public NearbyRiderAvailability {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
