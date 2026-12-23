package com.tomatolive.modules.eval.service;

import com.tomatolive.modules.auth.entity.AppUser;
import com.tomatolive.modules.auth.entity.UserRole;
import com.tomatolive.modules.auth.repository.AppUserRepository;
import com.tomatolive.modules.auth.service.PasswordService;
import com.tomatolive.modules.dispatch.entity.RiderDispatchProfile;
import com.tomatolive.modules.dispatch.repository.RiderDispatchProfileRepository;
import com.tomatolive.modules.eval.dto.EvalActorsRequest;
import com.tomatolive.modules.eval.dto.EvalActorsResponse;
import com.tomatolive.modules.eval.dto.EvalActorsResponse.EvalActorDto;
import com.tomatolive.modules.eval.dto.EvalActorsResponse.EvalRiderDto;
import com.tomatolive.modules.restaurant.dto.UpdateRestaurantLocationRequest;
import com.tomatolive.modules.restaurant.service.RestaurantLocationService;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.rider.service.RiderLocationServiceImpl;
import com.tomatolive.security.CustomUserDetails;
import com.tomatolive.security.JwtService;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Provisions isolated test actors for automated evaluation runs only when {@code app.eval.enabled=true}.
 * Reuses existing {@link PasswordService}, {@link JwtService}, {@link RiderLocationService},
 * and {@link RestaurantLocationService}. Cleans up written Redis keys if a later step fails
 * so partial failures never leave orphaned online riders.
 * Never logs passwords, JWTs, or secrets.
 */
@Service
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true", matchIfMissing = false)
public class EvalActorsServiceImpl implements EvalActorsService {

    private static final Logger log = LoggerFactory.getLogger(EvalActorsServiceImpl.class);
    private static final double RIDER_COORD_STEP_DEG = 0.0005;
    private static final double RESTAURANT_COORD_STEP_DEG = 0.0002;
    private static final int RANDOM_PASSWORD_BYTES = 32;

    private final AppUserRepository appUserRepository;
    private final RiderDispatchProfileRepository riderDispatchProfileRepository;
    private final PasswordService passwordService;
    private final JwtService jwtService;
    private final RiderLocationService riderLocationService;
    private final RestaurantLocationService restaurantLocationService;
    private final StringRedisTemplate stringRedisTemplate;
    private final SecureRandom secureRandom = new SecureRandom();

    public EvalActorsServiceImpl(
            AppUserRepository appUserRepository,
            RiderDispatchProfileRepository riderDispatchProfileRepository,
            PasswordService passwordService,
            JwtService jwtService,
            RiderLocationService riderLocationService,
            RestaurantLocationService restaurantLocationService,
            StringRedisTemplate stringRedisTemplate
    ) {
        this.appUserRepository = appUserRepository;
        this.riderDispatchProfileRepository = riderDispatchProfileRepository;
        this.passwordService = passwordService;
        this.jwtService = jwtService;
        this.riderLocationService = riderLocationService;
        this.restaurantLocationService = restaurantLocationService;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    @Transactional
    public EvalActorsResponse provisionActors(EvalActorsRequest request) {
        validateRequest(request);

        double baseLat = request.getNear().getLat();
        double baseLng = request.getNear().getLng();
        int capacity = request.resolvedRiderCapacity();

        List<EvalRiderDto> createdRiders = new ArrayList<>();
        List<EvalActorDto> createdRestaurants = new ArrayList<>();
        List<EvalActorDto> createdCustomers = new ArrayList<>();
        List<UUID> seededRedisRiderIds = new ArrayList<>();

        try {
            for (int i = 0; i < request.getRiders(); i++) {
                AppUser rider = createAndSaveUser("Eval Rider", "rider", UserRole.RIDER);
                riderDispatchProfileRepository.saveAndFlush(
                        new RiderDispatchProfile(rider.getId(), capacity, 0)
                );

                double lat = clamp(baseLat + i * RIDER_COORD_STEP_DEG, -90.0, 90.0);
                double lng = clamp(baseLng + i * RIDER_COORD_STEP_DEG, -180.0, 180.0);
                // Register before calling updateLocation so cleanup still removes an orphaned GEO entry
                // if GEOADD succeeds and the subsequent last-seen SET fails.
                seededRedisRiderIds.add(rider.getId());
                riderLocationService.updateLocation(
                        toPrincipal(rider),
                        rider.getId(),
                        new UpdateRiderLocationRequest(lat, lng)
                );

                String token = jwtService.generateToken(rider);
                createdRiders.add(new EvalRiderDto(rider.getId(), token, capacity));
            }

            for (int i = 0; i < request.getRestaurants(); i++) {
                AppUser restaurant = createAndSaveUser("Eval Restaurant", "restaurant", UserRole.RESTAURANT);
                double lat = clamp(baseLat + i * RESTAURANT_COORD_STEP_DEG, -90.0, 90.0);
                double lng = clamp(baseLng - i * RESTAURANT_COORD_STEP_DEG, -180.0, 180.0);
                restaurantLocationService.upsertLocation(
                        toPrincipal(restaurant),
                        restaurant.getId(),
                        new UpdateRestaurantLocationRequest(lat, lng)
                );

                String token = jwtService.generateToken(restaurant);
                createdRestaurants.add(new EvalActorDto(restaurant.getId(), token));
            }

            for (int i = 0; i < request.getCustomers(); i++) {
                AppUser customer = createAndSaveUser("Eval Customer", "customer", UserRole.CUSTOMER);
                String token = jwtService.generateToken(customer);
                createdCustomers.add(new EvalActorDto(customer.getId(), token));
            }
        } catch (RuntimeException ex) {
            cleanupRedisRiders(seededRedisRiderIds);
            throw ex;
        }

        log.info("Provisioned eval actors: riders={} restaurants={} customers={} riderCapacity={}",
                createdRiders.size(), createdRestaurants.size(), createdCustomers.size(), capacity);
        return new EvalActorsResponse(createdRiders, createdRestaurants, createdCustomers);
    }

    private void validateRequest(EvalActorsRequest request) {
        if (request == null || request.getNear() == null) {
            throw new IllegalArgumentException("Request and 'near' coordinates are required.");
        }
        Double lat = request.getNear().getLat();
        Double lng = request.getNear().getLng();
        if (lat == null || !Double.isFinite(lat) || lat < -90.0 || lat > 90.0) {
            throw new IllegalArgumentException("Latitude must be between -90 and 90.");
        }
        if (lng == null || !Double.isFinite(lng) || lng < -180.0 || lng > 180.0) {
            throw new IllegalArgumentException("Longitude must be between -180 and 180.");
        }
        if (request.getRiders() < 0 || request.getRiders() > EvalActorsRequest.MAX_ACTORS_PER_ROLE) {
            throw new IllegalArgumentException("Riders count must be between 0 and " + EvalActorsRequest.MAX_ACTORS_PER_ROLE + ".");
        }
        if (request.getRestaurants() < 0 || request.getRestaurants() > EvalActorsRequest.MAX_ACTORS_PER_ROLE) {
            throw new IllegalArgumentException("Restaurants count must be between 0 and " + EvalActorsRequest.MAX_ACTORS_PER_ROLE + ".");
        }
        if (request.getCustomers() < 0 || request.getCustomers() > EvalActorsRequest.MAX_ACTORS_PER_ROLE) {
            throw new IllegalArgumentException("Customers count must be between 0 and " + EvalActorsRequest.MAX_ACTORS_PER_ROLE + ".");
        }
        int capacity = request.resolvedRiderCapacity();
        if (capacity < 1 || capacity > EvalActorsRequest.MAX_RIDER_CAPACITY) {
            throw new IllegalArgumentException("Rider capacity must be between 1 and " + EvalActorsRequest.MAX_RIDER_CAPACITY + ".");
        }
    }

    private AppUser createAndSaveUser(String label, String roleSlug, UserRole role) {
        String email = "eval-" + roleSlug + "-" + UUID.randomUUID() + "@eval.tomatolive.local";
        String encodedPassword = passwordService.encodePassword(generateRandomPassword());
        AppUser user = new AppUser(label, email, encodedPassword, role);
        return appUserRepository.saveAndFlush(user);
    }

    private String generateRandomPassword() {
        byte[] bytes = new byte[RANDOM_PASSWORD_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private CustomUserDetails toPrincipal(AppUser user) {
        return new CustomUserDetails(
                user.getId(),
                user.getEmail(),
                user.getPassword(),
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()))
        );
    }

    private void cleanupRedisRiders(List<UUID> riderIds) {
        for (UUID riderId : riderIds) {
            try {
                stringRedisTemplate.opsForGeo().remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderId.toString());
                stringRedisTemplate.delete(RiderLocationServiceImpl.lastSeenKey(riderId));
            } catch (RuntimeException ex) {
                log.warn("Failed to clean up Redis location for rolled-back eval riderId={}", riderId);
            }
        }
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
