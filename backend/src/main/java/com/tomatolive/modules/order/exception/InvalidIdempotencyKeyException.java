package com.tomatolive.modules.order.exception;

/**
 * Thrown when the Idempotency-Key header is missing, blank, or invalid.
 */
public class InvalidIdempotencyKeyException extends RuntimeException {

    public InvalidIdempotencyKeyException(String message) {
        super(message);
    }
}
