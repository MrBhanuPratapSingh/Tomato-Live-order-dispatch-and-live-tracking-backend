package com.tomatolive.modules.dispatch.exception;

/**
 * Thrown when an offer cannot be accepted or rejected due to its current state.
 */
public class OfferStateConflictException extends RuntimeException {

    public OfferStateConflictException(String message) {
        super(message);
    }
}
