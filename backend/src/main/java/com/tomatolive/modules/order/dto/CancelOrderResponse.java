package com.tomatolive.modules.order.dto;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Response returned by {@code POST /api/orders/{id}/cancel}.
 * When {@code refundRequired} is true ({@code paymentStatus == REFUND_PENDING}),
 * the refund has NOT been processed and still requires manual or provider handling.
 */
public record CancelOrderResponse(
        UUID orderId,
        OrderStatus status,
        PaymentStatus paymentStatus,
        UUID assignedRiderId,
        boolean alreadyCancelled,
        int expiredOfferCount,
        boolean capacityReleased,
        boolean refundRequired,
        String message,
        Instant cancelledAt
) {
}
