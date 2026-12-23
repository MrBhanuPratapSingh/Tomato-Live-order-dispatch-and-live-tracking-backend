package com.tomatolive.modules.support.enums;

/**
 * Machine-readable delay and status classifications for customer support and operations visibility.
 */
public enum DelayReason {
    PAYMENT_PENDING,
    KITCHEN_PREP_DELAY,
    MISSING_RESTAURANT_LOCATION,
    NO_NEARBY_RIDERS,
    OFFER_EXPIRED_OR_REJECTED,
    DISPATCH_IN_PROGRESS,
    RIDER_OFFLINE,
    RIDER_EN_ROUTE_TO_PICKUP_DELAY,
    DELIVERY_IN_PROGRESS_DELAY,
    ORDER_CANCELLED,
    ORDER_DELIVERED,
    ON_TRACK,
    UNKNOWN
}
