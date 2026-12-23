package com.tomatolive.modules.tracking.enums;

/**
 * High-level ETA phase explaining how {@code etaMinutes} was derived or why it is unavailable.
 */
public enum EtaPhase {
    PREPARING,
    AWAITING_RIDER,
    TO_PICKUP,
    TO_DESTINATION,
    RIDER_OFFLINE,
    COMPLETED,
    CANCELLED
}
