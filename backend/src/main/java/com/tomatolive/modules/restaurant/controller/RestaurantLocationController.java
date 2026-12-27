package com.tomatolive.modules.restaurant.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.modules.restaurant.dto.RestaurantSummaryResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.service.RestaurantLocationService;
import com.tomatolive.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for managing restaurant pickup coordinates used by rider dispatch.
 */
@RestController
@RequestMapping("/api/restaurants")
@Tag(name = "Restaurant Location", description = "Restaurant pickup coordinates for rider dispatch searches")
public class RestaurantLocationController {

    private final RestaurantLocationService restaurantLocationService;

    public RestaurantLocationController(RestaurantLocationService restaurantLocationService) {
        this.restaurantLocationService = restaurantLocationService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')")
    @Operation(
            summary = "List available restaurants",
            description = "Returns safe read-only restaurant summaries (id, name, locationConfigured, coordinates) "
                    + "without exposing emails, password hashes, or sensitive account details."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Restaurant list returned"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    })
    public ResponseEntity<List<RestaurantSummaryResponse>> listRestaurants() {
        return ResponseEntity.ok(restaurantLocationService.listRestaurants());
    }

    @PutMapping("/{id}/location")
    @PreAuthorize("hasRole('RESTAURANT')")
    @Operation(
            summary = "Create or update authenticated restaurant's pickup location",
            description = "RESTAURANT role only. The path restaurant ID must match the authenticated user's UUID. "
                    + "These coordinates are used as the Redis GEO search origin for automatic rider dispatch."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Restaurant location saved"),
            @ApiResponse(responseCode = "400", description = "Null or out-of-range coordinates",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Non-RESTAURANT role or restaurant ID mismatch",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<RestaurantLocationResponse> upsertLocation(
            @AuthenticationPrincipal CustomUserDetails actor,
            @PathVariable("id") UUID restaurantId,
            @Valid @RequestBody UpdateRestaurantLocationRequest request
    ) {
        RestaurantLocationResponse response = restaurantLocationService.upsertLocation(actor, restaurantId, request);
        return ResponseEntity.ok(response);
    }
}
