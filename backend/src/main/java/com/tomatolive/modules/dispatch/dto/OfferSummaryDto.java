package com.tomatolive.modules.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/**
 * Contract item for GET /api/riders/{id}/offers.
 */
public record OfferSummaryDto(
        @JsonProperty("offer_id") UUID offerId,
        @JsonProperty("order_id") UUID orderId
) {
}
