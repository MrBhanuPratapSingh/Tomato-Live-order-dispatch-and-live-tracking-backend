package com.tomatolive.modules.order.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.order.dto.CancelOrderRequest;
import com.tomatolive.modules.order.dto.CancelOrderResponse;
import com.tomatolive.modules.order.dto.CreateOrderRequest;
import com.tomatolive.modules.order.dto.OrderResponse;
import com.tomatolive.modules.order.dto.RedispatchResponse;
import com.tomatolive.modules.order.dto.UpdateOrderStatusRequest;
import com.tomatolive.modules.order.service.OrderService;
import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for customer order creation and lifecycle status updates.
 */
@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Endpoints for placing and managing orders")
public class OrderController {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Create a new order",
            description = "CUSTOMER role only. Requires Idempotency-Key header. "
                    + "Customer identity is taken from the authenticated JWT principal."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Order created (or original order returned on idempotent retry)"),
            @ApiResponse(responseCode = "400", description = "Validation error, missing Idempotency-Key, or invalid restaurant role",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Authenticated user does not have CUSTOMER role"),
            @ApiResponse(responseCode = "404", description = "Restaurant not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Idempotency-Key reused with a different payload",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<OrderResponse> createOrder(
            @AuthenticationPrincipal CustomUserDetails customer,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = true) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        OrderResponse response = orderService.createOrder(customer, request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}")
    @Operation(
            summary = "Get order details by ID",
            description = "Accessible by the owning CUSTOMER, owning RESTAURANT, assigned RIDER, or ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Order returned"),
            @ApiResponse(responseCode = "400", description = "Invalid UUID format",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Authenticated user does not have access to this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<OrderResponse> getOrderById(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID orderId
    ) {
        return ResponseEntity.ok(orderService.getOrderById(actor, orderId));
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('RESTAURANT', 'RIDER')")
    @Operation(
            summary = "Update order status",
            description = "Allowed transitions: PLACED -> ACCEPTED (owning RESTAURANT, only when payment_status is PAID; "
                    + "the verified payment.succeeded webhook can also perform this transition), "
                    + "ACCEPTED -> READY (owning RESTAURANT; triggers asynchronous rider dispatch), "
                    + "and READY -> PICKED_UP -> DELIVERED (assigned RIDER only). "
                    + "Invalid transitions are rejected. "
                    + "CUSTOMER and ADMIN roles cannot update order status directly (least-privilege policy). "
                    + "Cancellation is managed separately."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Order status updated"),
            @ApiResponse(responseCode = "400", description = "Invalid or missing status value",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Forbidden role, non-owning restaurant, or unassigned rider",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Invalid status transition or concurrent modification conflict",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<OrderResponse> updateOrderStatus(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID orderId,
            @Valid @RequestBody UpdateOrderStatusRequest request
    ) {
        OrderResponse response = orderService.updateOrderStatus(actor, orderId, request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/dispatch")
    @PreAuthorize("hasAnyRole('RESTAURANT', 'ADMIN')")
    @Operation(
            summary = "Retry asynchronous dispatch for an unassigned READY order",
            description = "Owning RESTAURANT or ADMIN only. Re-publishes the existing OrderReadyEvent to RabbitMQ "
                    + "using the restaurant's saved pickup coordinates. Never changes order status or creates offers directly."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Dispatch retry event accepted and queued"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Forbidden role or non-owning restaurant",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Order not READY, already assigned, or restaurant location missing",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<RedispatchResponse> retryDispatch(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID orderId
    ) {
        RedispatchResponse response = orderService.retryDispatch(actor, orderId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'RESTAURANT', 'ADMIN')")
    @Operation(
            summary = "Cancel an order",
            description = "Idempotent cancellation endpoint. CUSTOMER may cancel own PLACED orders only. "
                    + "RESTAURANT may cancel own PLACED, ACCEPTED, or READY orders only when no rider is assigned. "
                    + "ADMIN may cancel any non-DELIVERED order. RIDER is forbidden. "
                    + "Pending rider offers are expired, assigned rider capacity is released once, "
                    + "and already-PAID orders move to REFUND_PENDING (refund is NOT processed automatically)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Order cancelled (or already cancelled idempotently)"),
            @ApiResponse(responseCode = "400", description = "Invalid UUID or cancellation reason too long",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Forbidden role or user does not own this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Order cannot be cancelled in its current status or concurrent modification conflict",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<CancelOrderResponse> cancelOrder(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID orderId,
            @Valid @RequestBody(required = false) CancelOrderRequest request
    ) {
        return ResponseEntity.ok(orderService.cancelOrder(actor, orderId, request));
    }
}
