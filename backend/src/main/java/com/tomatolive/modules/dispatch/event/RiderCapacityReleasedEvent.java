package com.tomatolive.modules.dispatch.event;

import java.time.Instant;
import java.util.UUID;

/**
 * In-process event published when cancelling an assigned order atomically releases
 * one unit of rider capacity. Consumed AFTER_COMMIT to trigger bounded redispatch
 * without emitting duplicate events or failing the originating cancellation.
 */
public record RiderCapacityReleasedEvent(
        UUID orderId,
        UUID riderId,
        Instant releasedAt
) {
}
