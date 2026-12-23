package com.tomatolive.modules.tracking.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import com.tomatolive.modules.tracking.service.OrderTrackingService;
import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Exposes the Server-Sent Events (SSE) endpoint for live customer order tracking.
 */
@RestController
@RequestMapping("/api/orders")
@Tag(name = "Order Tracking", description = "Live order tracking and ETA updates via SSE")
public class OrderTrackingController {

    private static final String SSE_CONTENT_TYPE_UTF8 = "text/event-stream;charset=UTF-8";
    private static final String HEADER_X_ACCEL_BUFFERING = "X-Accel-Buffering";

    private final OrderTrackingService orderTrackingService;
    private final OrderTrackingHub orderTrackingHub;

    public OrderTrackingController(
            OrderTrackingService orderTrackingService,
            OrderTrackingHub orderTrackingHub
    ) {
        this.orderTrackingService = orderTrackingService;
        this.orderTrackingHub = orderTrackingHub;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CUSTOMER', 'ADMIN')")
    @Operation(
            summary = "Stream live order tracking updates via SSE",
            description = "Owning CUSTOMER or ADMIN only. Authenticates strictly via the Authorization: Bearer JWT header "
                    + "(never query parameters). Loads one read-only snapshot from PostgreSQL/Redis, releases the DB "
                    + "connection, then streams snapshot, order-status, rider-assigned, rider-location, rider-offline, "
                    + "and keepalive events."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "SSE stream established; initial snapshot event sent immediately"),
            @ApiResponse(responseCode = "400", description = "Invalid order UUID format",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer JWT"),
            @ApiResponse(responseCode = "403", description = "Forbidden role or customer does not own this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public SseEmitter trackOrder(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID orderId,
            HttpServletResponse response
    ) {
        // Perform read-only authorization and snapshot load BEFORE opening the SSE stream or holding any DB connection.
        OrderTrackingSnapshot initialSnapshot = orderTrackingService.getTrackingSnapshot(actor, orderId);

        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(SSE_CONTENT_TYPE_UTF8);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader(HEADER_X_ACCEL_BUFFERING, "no");

        return orderTrackingHub.register(initialSnapshot);
    }
}
