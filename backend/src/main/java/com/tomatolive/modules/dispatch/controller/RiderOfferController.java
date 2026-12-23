package com.tomatolive.modules.dispatch.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.dispatch.dto.OfferActionResponse;
import com.tomatolive.modules.dispatch.dto.RiderOffersResponse;
import com.tomatolive.modules.dispatch.service.DispatchService;
import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for riders to view, accept, and reject dispatch offers.
 */
@RestController
@RequestMapping("/api/riders/{id}/offers")
@Tag(name = "Rider Offers", description = "Automatic dispatch offer viewing, acceptance, and rejection")
public class RiderOfferController {

    private final DispatchService dispatchService;

    public RiderOfferController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Get active pending offers for the authenticated rider",
            description = "Returns {\"offers\":[{\"offer_id\":\"...\",\"order_id\":\"...\"}]}. "
                    + "Expired offers are excluded and queued for fallback dispatch."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Pending offers returned"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Non-RIDER role or rider ID mismatch")
    })
    public ResponseEntity<RiderOffersResponse> getPendingOffers(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID riderId
    ) {
        return ResponseEntity.ok(dispatchService.getPendingOffers(actor, riderId));
    }

    @PostMapping("/{offerId}/accept")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Accept a pending dispatch offer",
            description = "Atomically assigns the order to the rider and reserves a capacity slot "
                    + "using PostgreSQL row locking, unique indexes, and an atomic capacity UPDATE."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Offer accepted and order assigned"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Non-RIDER role, rider ID mismatch, or offer belongs to another rider"),
            @ApiResponse(responseCode = "404", description = "Offer or order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Offer expired, invalid state, order already assigned, or rider at capacity",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<OfferActionResponse> acceptOffer(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID riderId,
            @PathVariable("offerId") UUID offerId
    ) {
        return ResponseEntity.ok(dispatchService.acceptOffer(actor, riderId, offerId));
    }

    @PostMapping("/{offerId}/reject")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Reject a pending dispatch offer",
            description = "Marks the offer REJECTED and triggers asynchronous fallback dispatch to the next eligible rider."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Offer rejected"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Non-RIDER role, rider ID mismatch, or offer belongs to another rider"),
            @ApiResponse(responseCode = "404", description = "Offer not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Offer is no longer pending",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<OfferActionResponse> rejectOffer(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID riderId,
            @PathVariable("offerId") UUID offerId
    ) {
        return ResponseEntity.ok(dispatchService.rejectOffer(actor, riderId, offerId));
    }
}
