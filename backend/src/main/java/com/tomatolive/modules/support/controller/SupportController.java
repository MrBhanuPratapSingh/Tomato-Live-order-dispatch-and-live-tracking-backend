package com.tomatolive.modules.support.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.support.dto.SupportAskRequest;
import com.tomatolive.modules.support.dto.SupportAskResponse;
import com.tomatolive.modules.support.service.SupportService;
import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoint for grounded AI-assisted customer support questions.
 */
@RestController
@RequestMapping("/api/support")
@Tag(name = "Support", description = "Grounded AI-assisted customer support and delay diagnostics")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/ask")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'ADMIN')")
    @Operation(
            summary = "Ask a support question about an order",
            description = "Requires Bearer JWT with CUSTOMER or ADMIN role. "
                    + "Caller identity is always taken from the authenticated JWT principal, never from the request body. "
                    + "CUSTOMER may omit orderId to query their latest order; ADMIN must supply orderId explicitly. "
                    + "Answers are grounded in verified order, payment, dispatch, tracking, and Redis presence data "
                    + "with automatic deterministic fallback if optional external AI is disabled or unavailable."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Grounded support answer returned",
                    content = @Content(schema = @Schema(implementation = SupportAskResponse.class))),
            @ApiResponse(responseCode = "400", description = "Validation error, malformed UUID, or missing orderId for ADMIN",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer JWT"),
            @ApiResponse(responseCode = "403", description = "Forbidden role or customer does not own this order",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found or customer has no orders",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<SupportAskResponse> ask(
            @AuthenticationPrincipal CustomUserDetails actor,
            @Valid @RequestBody SupportAskRequest request
    ) {
        return ResponseEntity.ok(supportService.ask(actor, request));
    }
}
