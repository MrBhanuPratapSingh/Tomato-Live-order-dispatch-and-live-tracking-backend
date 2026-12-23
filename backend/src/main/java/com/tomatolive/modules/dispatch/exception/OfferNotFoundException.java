package com.tomatolive.modules.dispatch.exception;

import java.util.UUID;

/**
 * Thrown when a requested dispatch offer does not exist.
 */
public class OfferNotFoundException extends RuntimeException {

    public OfferNotFoundException(UUID offerId) {
        super("Offer with ID '" + offerId + "' was not found.");
    }
}
