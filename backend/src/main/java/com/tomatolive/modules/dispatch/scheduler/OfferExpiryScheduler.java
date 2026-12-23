package com.tomatolive.modules.dispatch.scheduler;

import com.tomatolive.modules.dispatch.service.DispatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically expires overdue PENDING rider offers and triggers fallback dispatch.
 */
@Component
public class OfferExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(OfferExpiryScheduler.class);

    private final DispatchService dispatchService;

    public OfferExpiryScheduler(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.expiry-sweep-interval-ms:5000}")
    public void sweepExpiredOffers() {
        try {
            int expired = dispatchService.expireOverdueOffers();
            if (expired > 0) {
                log.info("Expired {} overdue dispatch offer(s) and queued fallback events", expired);
            }
        } catch (RuntimeException ex) {
            log.error("Offer expiry sweep failed", ex);
        }
    }
}
