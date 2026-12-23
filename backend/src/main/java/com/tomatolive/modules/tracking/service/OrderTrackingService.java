package com.tomatolive.modules.tracking.service;

import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.security.CustomUserDetails;
import java.util.UUID;

/**
 * Assembles authorized live tracking snapshots for customer orders.
 */
public interface OrderTrackingService {

    /**
     * Loads the order, verifies that {@code actor} is either the owning CUSTOMER or an ADMIN,
     * fetches live rider coordinates from Redis only when relevant and online, and computes ETA.
     */
    OrderTrackingSnapshot getTrackingSnapshot(CustomUserDetails actor, UUID orderId);
}
