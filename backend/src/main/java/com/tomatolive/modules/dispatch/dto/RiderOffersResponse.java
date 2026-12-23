package com.tomatolive.modules.dispatch.dto;

import java.util.List;

/**
 * Response contract for GET /api/riders/{id}/offers:
 * {"offers":[{"offer_id":"...","order_id":"..."}]}
 */
public record RiderOffersResponse(List<OfferSummaryDto> offers) {
}
