package com.tomatolive.modules.dispatch.service;

import com.tomatolive.modules.dispatch.dto.OfferActionResponse;
import com.tomatolive.modules.dispatch.dto.RiderOffersResponse;
import com.tomatolive.modules.dispatch.event.OrderReadyEvent;
import com.tomatolive.security.CustomUserDetails;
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
}
