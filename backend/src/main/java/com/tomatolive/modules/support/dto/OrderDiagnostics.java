package com.tomatolive.modules.support.dto;

import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import java.time.Instant;
import java.util.List;

/**
 * Aggregated verified read-only facts collected from backend support tools for a single order.
 */
public record OrderDiagnostics(
        OrderTrackingSnapshot trackingSnapshot,
        PaymentDiagnostics payment,
        DispatchDiagnostics dispatch,
        NearbyRiderAvailability nearbyRiders,
        Instant verifiedPickedUpAt,
        List<String> toolsUsed
) {
    public OrderDiagnostics {
        toolsUsed = toolsUsed == null ? List.of() : List.copyOf(toolsUsed);
    }
}
