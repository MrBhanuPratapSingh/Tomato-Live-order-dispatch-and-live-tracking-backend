package com.tomatolive.modules.support.dto;

import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import java.time.Instant;
import java.util.List;

/**
 * Sanitized read-only payment diagnostics for a single authorized order.
 * Contains no raw webhook bodies, secrets, or customer PII.
 */
public record PaymentDiagnostics(
        PaymentStatus paymentStatus,
        int webhookEventCount,
        String latestEventType,
        WebhookProcessingStatus latestProcessingStatus,
        Instant latestEventReceivedAt,
        Instant verifiedPaidAcceptedAt,
        List<String> evidence
) {
    public PaymentDiagnostics {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
