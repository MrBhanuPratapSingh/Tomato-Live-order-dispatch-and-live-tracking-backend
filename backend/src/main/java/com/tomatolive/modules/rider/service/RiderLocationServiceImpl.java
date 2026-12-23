package com.tomatolive.modules.rider.service;

import com.tomatolive.modules.rider.dto.NearbyRiderResponse;
import com.tomatolive.modules.rider.dto.RiderLocationResponse;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.tracking.event.RiderLocationUpdatedEvent;
import com.tomatolive.security.CustomUserDetails;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Stores live rider coordinates in Redis GEO without persisting GPS history in PostgreSQL.
 * Riders are expected to send GPS updates approximately every 5 seconds.
 * A rider is considered online while the last update is no older than 60 seconds.
 */
@Service
public class RiderLocationServiceImpl implements RiderLocationService {

    public static final String RIDERS_GEO_KEY = "tomato:riders:locations";
    public static final String RIDER_LAST_SEEN_PREFIX = "tomato:riders:last-seen:";
    public static final Duration ONLINE_TTL = Duration.ofSeconds(60);

    private static final String ROLE_RIDER = "ROLE_RIDER";

    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final Clock clock;

    @Autowired
    public RiderLocationServiceImpl(
            StringRedisTemplate redisTemplate,
            ApplicationEventPublisher applicationEventPublisher
    ) {
        this(redisTemplate, applicationEventPublisher, Clock.systemUTC());
    }

    public RiderLocationServiceImpl(
            StringRedisTemplate redisTemplate,
            ApplicationEventPublisher applicationEventPublisher,
            Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.applicationEventPublisher = applicationEventPublisher;
        this.clock = clock;
    }

    @Override
    public RiderLocationResponse updateLocation(
            CustomUserDetails actor,
            UUID riderId,
            UpdateRiderLocationRequest request
    ) {
        validateRiderAuthorization(actor, riderId);
        if (request == null) {
            throw new IllegalArgumentException("Location request must not be null.");
        }
        validateCoordinates(request.getLatitude(), request.getLongitude());

        Instant now = clock.instant();
        double latitude = request.getLatitude();
        double longitude = request.getLongitude();
        String member = riderId.toString();

        // Redis GEOADD expects (longitude, latitude) and overwrites any previous coordinate for the same member.
        redisTemplate.opsForGeo().add(RIDERS_GEO_KEY, new Point(longitude, latitude), member);
        redisTemplate.opsForValue().set(lastSeenKey(riderId), String.valueOf(now.toEpochMilli()), ONLINE_TTL);

        // Published strictly after both Redis writes succeed; failures propagate without emitting an event.
        applicationEventPublisher.publishEvent(new RiderLocationUpdatedEvent(
                riderId,
                latitude,
                longitude,
                now
        ));

        return new RiderLocationResponse(riderId, latitude, longitude, now, true);
    }

    @Override
    public boolean isRiderOnline(UUID riderId) {
        return getLastSeen(riderId).isPresent();
    }

    @Override
    public Optional<Instant> getLastSeen(UUID riderId) {
        if (riderId == null) {
            return Optional.empty();
        }
        String rawTimestamp = redisTemplate.opsForValue().get(lastSeenKey(riderId));
        if (rawTimestamp == null || rawTimestamp.isBlank()) {
            return Optional.empty();
        }
        try {
            long epochMillis = Long.parseLong(rawTimestamp.trim());
            Instant lastSeen = Instant.ofEpochMilli(epochMillis);
            if (lastSeen.plus(ONLINE_TTL).isBefore(clock.instant())) {
                return Optional.empty();
            }
            return Optional.of(lastSeen);
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<RiderLocationSnapshot> getRiderLocation(UUID riderId) {
        if (riderId == null) {
            return Optional.empty();
        }

        // Gate strictly on online TTL before reading GEO so expired coordinates are never returned.
        // Intentionally read-only: avoids deleting a freshly written GEO entry racing with last-seen SET.
        Optional<Instant> lastSeen = getLastSeen(riderId);
        if (lastSeen.isEmpty()) {
            return Optional.empty();
        }

        List<Point> positions = redisTemplate.opsForGeo().position(RIDERS_GEO_KEY, riderId.toString());
        if (positions == null || positions.isEmpty() || positions.get(0) == null) {
            return Optional.empty();
        }

        Point point = positions.get(0);
        double latitude = point.getY();
        double longitude = point.getX();
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)) {
            return Optional.empty();
        }

        return Optional.of(new RiderLocationSnapshot(riderId, latitude, longitude, lastSeen.get()));
    }

    @Override
    public List<NearbyRiderResponse> findNearbyOnlineRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    ) {
        GeoResults<GeoLocation<String>> results = searchGeoRiders(latitude, longitude, radiusKm, limit);
        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        GeoOperations<String, String> geoOps = redisTemplate.opsForGeo();
        List<NearbyRiderResponse> onlineRiders = new ArrayList<>();
        for (GeoResult<GeoLocation<String>> result : results.getContent()) {
            GeoLocation<String> location = result.getContent();
            if (location == null || location.getName() == null || location.getPoint() == null) {
                continue;
            }

            UUID riderId;
            try {
                riderId = UUID.fromString(location.getName());
            } catch (IllegalArgumentException ex) {
                continue;
            }

            Optional<Instant> lastSeen = getLastSeen(riderId);
            if (lastSeen.isEmpty()) {
                // Prune expired/offline riders from the live GEO set so they are not surfaced again.
                geoOps.remove(RIDERS_GEO_KEY, location.getName());
                continue;
            }

            Point point = location.getPoint();
            double distanceKm = result.getDistance() != null ? result.getDistance().getValue() : 0.0;
            onlineRiders.add(new NearbyRiderResponse(
                    riderId,
                    point.getY(),
                    point.getX(),
                    distanceKm,
                    lastSeen.get()
            ));
        }

        return onlineRiders;
    }

    @Override
    public int countNearbyOnlineRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    ) {
        GeoResults<GeoLocation<String>> results = searchGeoRiders(latitude, longitude, radiusKm, limit);
        if (results == null || results.getContent().isEmpty()) {
            return 0;
        }

        int onlineCount = 0;
        // Strictly read-only: never prunes or mutates Redis GEO entries.
        for (GeoResult<GeoLocation<String>> result : results.getContent()) {
            GeoLocation<String> location = result.getContent();
            if (location == null || location.getName() == null) {
                continue;
            }
            UUID riderId;
            try {
                riderId = UUID.fromString(location.getName());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (getLastSeen(riderId).isPresent()) {
                onlineCount++;
            }
        }
        return onlineCount;
    }

    private GeoResults<GeoLocation<String>> searchGeoRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    ) {
        validateCoordinates(latitude, longitude);
        if (!Double.isFinite(radiusKm) || radiusKm <= 0) {
            throw new IllegalArgumentException("Search radius must be a positive number.");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("Result limit must be greater than zero.");
        }

        GeoSearchCommandArgs args = GeoSearchCommandArgs.newGeoSearchArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending()
                .limit(limit);

        return redisTemplate.opsForGeo().search(
                RIDERS_GEO_KEY,
                GeoReference.fromCoordinate(longitude, latitude),
                new Distance(radiusKm, Metrics.KILOMETERS),
                args
        );
    }

    public static String lastSeenKey(UUID riderId) {
        return RIDER_LAST_SEEN_PREFIX + riderId;
    }

    private void validateRiderAuthorization(CustomUserDetails actor, UUID riderId) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated rider principal is required.");
        }
        boolean isRider = actor.getAuthorities().stream()
                .anyMatch(authority -> ROLE_RIDER.equals(authority.getAuthority()));
        if (!isRider) {
            throw new AccessDeniedException("Only riders can update rider locations.");
        }
        if (riderId == null || !actor.getUserId().equals(riderId)) {
            throw new AccessDeniedException("Riders can only update their own location.");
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
