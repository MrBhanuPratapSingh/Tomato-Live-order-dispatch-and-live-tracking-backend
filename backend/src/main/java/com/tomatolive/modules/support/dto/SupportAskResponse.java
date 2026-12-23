package com.tomatolive.modules.support.dto;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Grounded customer support response returned by {@code POST /api/support/ask}.
 * Contains no customer PII, rider emails, passwords, or secrets.
 */
public record SupportAskResponse(
        UUID orderId,
        String answer,
        OrderStatus orderStatus,
        PaymentStatus paymentStatus,
        Integer etaMinutes,
        EtaPhase etaPhase,
        boolean riderOnline,
        DelayClassification delayClassification,
        List<String> toolsUsed,
        String answerSource,
        Instant answeredAt
) {
    public SupportAskResponse {
        toolsUsed = toolsUsed == null ? List.of() : List.copyOf(toolsUsed);
    }
}
