package com.tomatolive.modules.rider.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.rider.dto.RiderLocationResponse;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for rider GPS location updates stored in Redis GEO.
 */
@RestController
@RequestMapping("/api/riders")
@Tag(name = "Rider Location", description = "Live GPS location updates backed by Redis GEO")
public class RiderLocationController {

    private final RiderLocationService riderLocationService;

    public RiderLocationController(RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Update authenticated rider's live GPS location",
            description = "RIDER role only. The path rider ID must match the authenticated user's UUID. "
                    + "Clients are expected to send updates approximately every 5 seconds. "
                    + "A rider is considered online while the last update is no older than 60 seconds "
                    + "(stored in Redis GEO with a 60-second TTL last-seen key; no PostgreSQL GPS history)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Location updated in Redis"),
            @ApiResponse(responseCode = "400", description = "Null or out-of-range coordinates",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Non-RIDER role or rider ID does not match authenticated user",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<RiderLocationResponse> updateLocation(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID riderId,
            @Valid @RequestBody UpdateRiderLocationRequest request
    ) {
        RiderLocationResponse response = riderLocationService.updateLocation(actor, riderId, request);
        return ResponseEntity.ok(response);
    }
}
