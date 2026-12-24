package com.tomatolive.modules.dispatch.service;

import com.tomatolive.modules.dispatch.dto.OfferActionResponse;
import com.tomatolive.modules.dispatch.dto.RiderOffersResponse;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.security.CustomUserDetails;
import java.time.Duration;
import java.util.UUID;

/**
 * Asynchronous rider dispatch and offer management operations.
 */
public interface DispatchService {

    void processOrderReady(OrderReadyEvent event);

    RiderOffersResponse getPendingOffers(CustomUserDetails actor, UUID riderId);

    OfferActionResponse acceptOffer(CustomUserDetails actor, UUID riderId, UUID offerId);

    OfferActionResponse rejectOffer(CustomUserDetails actor, UUID riderId, UUID offerId);

    int expireOverdueOffers();

    /**
     * Re-publishes {@link OrderReadyEvent} for bounded batches of unassigned READY orders that
     * have a configured restaurant location and no active non-expired PENDING offer.
     *
     * @param limit    maximum number of orders to evaluate in this pass
     * @param cooldown minimum time between repeated retries for the same order (zero bypasses check)
     * @return number of redispatch events published to RabbitMQ
     */
    int requeueUnassignedReadyOrders(int limit, Duration cooldown);
}
