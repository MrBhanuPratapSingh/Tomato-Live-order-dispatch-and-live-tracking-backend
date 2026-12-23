package com.tomatolive.modules.order.exception;

/**
 * Thrown when an Idempotency-Key is reused by the same customer with a different request payload.
 */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException() {
        super("Idempotency-Key was already used with a different request payload.");
    }
}
