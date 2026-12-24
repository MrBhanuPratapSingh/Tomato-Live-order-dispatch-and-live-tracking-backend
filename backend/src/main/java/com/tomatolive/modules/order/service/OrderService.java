package com.tomatolive.modules.order.service;

import com.tomatolive.modules.order.dto.CancelOrderRequest;
import com.tomatolive.modules.order.dto.CancelOrderResponse;
import com.tomatolive.modules.order.dto.CreateOrderRequest;
import com.tomatolive.modules.order.dto.OrderResponse;
import com.tomatolive.modules.order.dto.RedispatchResponse;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.security.CustomUserDetails;
import java.util.UUID;

/**
 * Defines order placement, status transition, dispatch retry, and cancellation operations.
 */
public interface OrderService {

    OrderResponse createOrder(CustomUserDetails customer, CreateOrderRequest request, String idempotencyKey);

    OrderResponse getOrderById(CustomUserDetails actor, UUID orderId);

    OrderResponse updateOrderStatus(CustomUserDetails actor, UUID orderId, UpdateOrderStatusRequest request);

    RedispatchResponse retryDispatch(CustomUserDetails actor, UUID orderId);

    CancelOrderResponse cancelOrder(CustomUserDetails actor, UUID orderId, CancelOrderRequest request);
}
