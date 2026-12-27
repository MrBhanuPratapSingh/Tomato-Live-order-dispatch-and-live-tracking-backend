package com.tomatolive.modules.restaurant.service;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.restaurant.dto.RestaurantLocationResponse;
import com.tomatolive.modules.restaurant.dto.RestaurantSummaryResponse;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.security.CustomUserDetails;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Allows an authenticated RESTAURANT user to create or update only their own pickup location.
 */
@Service
public class RestaurantLocationServiceImpl implements RestaurantLocationService {

    private static final String ROLE_RESTAURANT = "ROLE_RESTAURANT";

    private final RestaurantLocationRepository restaurantLocationRepository;
    private final AppUserRepository appUserRepository;
    private final Clock clock;

    @Autowired
    public RestaurantLocationServiceImpl(
            RestaurantLocationRepository restaurantLocationRepository,
            AppUserRepository appUserRepository
    ) {
        this(restaurantLocationRepository, appUserRepository, Clock.systemUTC());
    }

    public RestaurantLocationServiceImpl(
            RestaurantLocationRepository restaurantLocationRepository,
            AppUserRepository appUserRepository,
            Clock clock
    ) {
        this.restaurantLocationRepository = restaurantLocationRepository;
        this.appUserRepository = appUserRepository;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<RestaurantSummaryResponse> listRestaurants() {
        List<AppUser> restaurants = appUserRepository.findByRoleOrderByNameAscCreatedAtAsc(UserRole.RESTAURANT);
        if (restaurants.isEmpty()) {
            return List.of();
        }
        Map<UUID, RestaurantLocation> locationsByRestaurantId = new HashMap<>();
        for (RestaurantLocation location : restaurantLocationRepository.findAll()) {
            if (location != null && location.getRestaurantId() != null) {
                locationsByRestaurantId.put(location.getRestaurantId(), location);
            }
        }
        List<RestaurantSummaryResponse> summaries = new ArrayList<>(restaurants.size());
        for (AppUser restaurant : restaurants) {
            RestaurantLocation location = locationsByRestaurantId.get(restaurant.getId());
            summaries.add(new RestaurantSummaryResponse(
                    restaurant.getId(),
                    restaurant.getName(),
                    location != null,
                    location != null ? location.getLatitude() : null,
                    location != null ? location.getLongitude() : null
            ));
        }
        return summaries;
    }

    @Override
    @Transactional
    public RestaurantLocationResponse upsertLocation(
            CustomUserDetails actor,
            UUID restaurantId,
            UpdateRestaurantLocationRequest request
    ) {
        validateRestaurantOwnership(actor, restaurantId);
        if (request == null) {
            throw new IllegalArgumentException("Location request must not be null.");
        }
        validateCoordinates(request.getLatitude(), request.getLongitude());

        RestaurantLocation location = restaurantLocationRepository.findById(restaurantId)
                .orElseGet(() -> new RestaurantLocation(restaurantId, request.getLatitude(), request.getLongitude()));

        location.setLatitude(request.getLatitude());
        location.setLongitude(request.getLongitude());
        location.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));

        RestaurantLocation saved = restaurantLocationRepository.saveAndFlush(location);
        return RestaurantLocationResponse.from(saved);
    }

    private void validateRestaurantOwnership(CustomUserDetails actor, UUID restaurantId) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated restaurant principal is required.");
        }
        boolean isRestaurant = actor.getAuthorities().stream()
                .anyMatch(authority -> ROLE_RESTAURANT.equals(authority.getAuthority()));
        if (!isRestaurant) {
            throw new AccessDeniedException("Only restaurants can configure restaurant locations.");
        }
        if (restaurantId == null || !actor.getUserId().equals(restaurantId)) {
            throw new AccessDeniedException("Restaurants can only update their own location.");
        }
    }

    private void validateCoordinates(Double latitude, Double longitude) {
        if (latitude == null || !Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new IllegalArgumentException("Latitude must be between -90 and 90.");
        }
        if (longitude == null || !Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new IllegalArgumentException("Longitude must be between -180 and 180.");
        }
    }
}
