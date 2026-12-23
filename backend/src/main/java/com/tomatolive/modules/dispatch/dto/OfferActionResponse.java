package com.tomatolive.modules.dispatch.dto;

import com.tomatolive.modules.dispatch.enums.OfferStatus;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Response returned after accepting or rejecting a dispatch offer.
 */
public record OfferActionResponse(
        UUID offerId,
        UUID orderId,
        UUID riderId,
        OfferStatus status,
        LocalDateTime respondedAt
) {
}
