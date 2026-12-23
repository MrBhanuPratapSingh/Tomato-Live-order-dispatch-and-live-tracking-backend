package com.tomatolive.modules.support.dto;

import java.time.Instant;
import java.util.List;

/**
 * Aggregated read-only dispatch offer diagnostics for a single authorized order.
 * Exposes counts and timestamps only — never other riders' identities or locations.
 */
public record DispatchDiagnostics(
        int totalOffers,
        int pendingOffers,
        int acceptedOffers,
        int rejectedOffers,
        int expiredOffers,
        boolean restaurantLocationConfigured,
        Instant verifiedRiderAcceptedAt,
        Instant latestOfferExpiresAt,
        List<String> evidence
) {
    public DispatchDiagnostics {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
