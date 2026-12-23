package com.tomatolive.modules.support.service;

import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.security.CustomUserDetails;
import java.util.UUID;

/**
 * Read-only backend tools providing verified order facts for customer support.
 * Every method enforces owning CUSTOMER or ADMIN authorization before reading order details.
 */
public interface SupportToolService {

    String TOOL_TRACKING_SNAPSHOT = "get_order_tracking_snapshot";
    String TOOL_PAYMENT_STATUS = "get_order_payment_status";
    String TOOL_DISPATCH_ATTEMPTS = "get_order_dispatch_attempts";
    String TOOL_NEARBY_ONLINE_RIDERS = "check_nearby_online_riders";

    OrderTrackingSnapshot getOrderTrackingSnapshot(CustomUserDetails actor, UUID orderId);

    PaymentDiagnostics getOrderPaymentStatus(CustomUserDetails actor, UUID orderId);

    DispatchDiagnostics getOrderDispatchAttempts(CustomUserDetails actor, UUID orderId);

    NearbyRiderAvailability checkNearbyOnlineRiders(CustomUserDetails actor, UUID orderId);

    OrderDiagnostics collectOrderDiagnostics(CustomUserDetails actor, UUID orderId);
}
