package com.tomatolive.modules.payment.exception;

/**
 * Thrown when a signed payment webhook contains malformed JSON or missing/invalid required fields.
 */
public class InvalidWebhookPayloadException extends RuntimeException {

    public InvalidWebhookPayloadException(String message) {
        super(message);
    }

    public InvalidWebhookPayloadException(String message, Throwable cause) {
        super(message, cause);
    }
}
