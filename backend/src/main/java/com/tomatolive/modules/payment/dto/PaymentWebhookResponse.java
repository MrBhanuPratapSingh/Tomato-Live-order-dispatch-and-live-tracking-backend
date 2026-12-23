package com.tomatolive.modules.payment.dto;

import java.util.UUID;

/**
 * Response returned by {@code POST /api/payments/webhook} after signature verification and processing.
 */
public record PaymentWebhookResponse(
        String eventId,
        String eventType,
        UUID orderId,
        String status,
        String message
) {
}
