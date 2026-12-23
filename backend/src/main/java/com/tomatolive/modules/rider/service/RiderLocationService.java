package com.tomatolive.modules.rider.service;

import com.tomatolive.modules.rider.dto.NearbyRiderResponse;
import com.tomatolive.modules.rider.dto.RiderLocationResponse;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.security.CustomUserDetails;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages live rider coordinates and online/offline presence in Redis.
 */
public interface RiderLocationService {

    RiderLocationResponse updateLocation(
            CustomUserDetails actor,
            UUID riderId,
            UpdateRiderLocationRequest request
    );

    boolean isRiderOnline(UUID riderId);

    Optional<Instant> getLastSeen(UUID riderId);

    /**
     * Returns the latest live coordinates for an online rider from Redis GEO.
     * Returns empty if the rider ID is null, offline, expired, or has no stored position.
     */
    Optional<RiderLocationSnapshot> getRiderLocation(UUID riderId);

    List<NearbyRiderResponse> findNearbyOnlineRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    );

    /**
     * Counts online riders within the specified radius without mutating or pruning Redis keys.
     * Intended for read-only diagnostics and customer support checks.
     */
    int countNearbyOnlineRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    );
}
