package com.tomatolive.modules.dispatch.exception;

import java.util.UUID;

/**
 * Thrown when a rider tries to accept an offer that has already expired.
 */
public class OfferExpiredException extends RuntimeException {

    public OfferExpiredException(UUID offerId) {
        super("Offer with ID '" + offerId + "' has expired.");
    }
}
