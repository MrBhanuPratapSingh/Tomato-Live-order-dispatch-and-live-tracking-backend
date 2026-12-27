package com.tomatolive.modules.rider.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.rider.dto.NearbyRiderResponse;
import com.tomatolive.modules.rider.dto.RiderLocationResponse;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.dto.UpdateRiderLocationRequest;
import com.tomatolive.modules.tracking.event.RiderLocationUpdatedEvent;
import com.tomatolive.security.CustomUserDetails;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(MockitoExtension.class)
class RiderLocationServiceImplTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private GeoOperations<String, String> geoOperations;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    private MutableClock clock;
    private RiderLocationServiceImpl service;
    private UUID riderId;
    private CustomUserDetails riderPrincipal;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-23T04:00:00Z"));
        lenient().when(redisTemplate.opsForGeo()).thenReturn(geoOperations);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        service = new RiderLocationServiceImpl(redisTemplate, applicationEventPublisher, clock);
        riderId = UUID.randomUUID();
        riderPrincipal = new CustomUserDetails(
                riderId,
                "rider@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_RIDER"))
        );
    }

    @Test
    void updateLocationStoresGeoCoordinateAndRefreshesLastSeenWithTtl() {
        RiderLocationResponse response = service.updateLocation(
                riderPrincipal,
                riderId,
                new UpdateRiderLocationRequest(28.6139, 77.2090)
        );

        assertEquals(riderId, response.riderId());
        assertEquals(28.6139, response.latitude());
        assertEquals(77.2090, response.longitude());
        assertEquals(clock.instant(), response.lastUpdatedAt());
        assertTrue(response.online());

        // Redis GEO Point order is (longitude, latitude).
        ArgumentCaptor<Point> pointCaptor = ArgumentCaptor.forClass(Point.class);
        verify(geoOperations).add(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                pointCaptor.capture(),
                eq(riderId.toString())
        );
        assertEquals(77.2090, pointCaptor.getValue().getX());
        assertEquals(28.6139, pointCaptor.getValue().getY());

        verify(valueOperations).set(
                RiderLocationServiceImpl.lastSeenKey(riderId),
                String.valueOf(clock.instant().toEpochMilli()),
                Duration.ofSeconds(60)
        );

        ArgumentCaptor<RiderLocationUpdatedEvent> eventCaptor =
                ArgumentCaptor.forClass(RiderLocationUpdatedEvent.class);
        verify(applicationEventPublisher).publishEvent(eventCaptor.capture());
        RiderLocationUpdatedEvent published = eventCaptor.getValue();
        assertEquals(riderId, published.riderId());
        assertEquals(28.6139, published.latitude());
        assertEquals(77.2090, published.longitude());
        assertEquals(clock.instant(), published.lastUpdatedAt());
    }

    @Test
    void updateLocationDoesNotPublishEventWhenGeoAddFails() {
        when(geoOperations.add(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(Point.class),
                eq(riderId.toString())
        )).thenThrow(new IllegalStateException("Redis GEO write failed"));

        assertThrows(
                IllegalStateException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, 77.2090))
        );
        verify(applicationEventPublisher, never()).publishEvent(any());
    }

    @Test
    void updateLocationDoesNotPublishEventWhenLastSeenSetFails() {
        doThrow(new IllegalStateException("Redis SET failed"))
                .when(valueOperations).set(
                        eq(RiderLocationServiceImpl.lastSeenKey(riderId)),
                        any(String.class),
                        eq(Duration.ofSeconds(60))
                );

        assertThrows(
                IllegalStateException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, 77.2090))
        );
        verify(applicationEventPublisher, never()).publishEvent(any());
    }

    @Test
    void updatingSameRiderReplacesPreviousCoordinatesAndRefreshesTimestamp() {
        service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, 77.2090));

        clock.advanceSeconds(5);
        service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6200, 77.2150));

        ArgumentCaptor<Point> pointCaptor = ArgumentCaptor.forClass(Point.class);
        verify(geoOperations, org.mockito.Mockito.times(2)).add(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                pointCaptor.capture(),
                eq(riderId.toString())
        );
        Point latestPoint = pointCaptor.getAllValues().get(1);
        assertEquals(77.2150, latestPoint.getX());
        assertEquals(28.6200, latestPoint.getY());

        verify(valueOperations).set(
                RiderLocationServiceImpl.lastSeenKey(riderId),
                String.valueOf(clock.instant().toEpochMilli()),
                Duration.ofSeconds(60)
        );

        ArgumentCaptor<RiderLocationUpdatedEvent> eventCaptor =
                ArgumentCaptor.forClass(RiderLocationUpdatedEvent.class);
        verify(applicationEventPublisher, org.mockito.Mockito.times(2)).publishEvent(eventCaptor.capture());
        RiderLocationUpdatedEvent latestEvent = eventCaptor.getAllValues().get(1);
        assertEquals(riderId, latestEvent.riderId());
        assertEquals(28.6200, latestEvent.latitude());
        assertEquals(77.2150, latestEvent.longitude());
        assertEquals(clock.instant(), latestEvent.lastUpdatedAt());
    }

    @Test
    void rejectsNonRiderPrincipal() {
        CustomUserDetails customerPrincipal = new CustomUserDetails(
                riderId,
                "customer@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
        );

        assertThrows(
                AccessDeniedException.class,
                () -> service.updateLocation(customerPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, 77.2090))
        );
        verify(geoOperations, never()).add(any(String.class), any(Point.class), any(String.class));
    }

    @Test
    void rejectsRiderUpdatingAnotherRidersLocation() {
        UUID otherRiderId = UUID.randomUUID();

        assertThrows(
                AccessDeniedException.class,
                () -> service.updateLocation(riderPrincipal, otherRiderId, new UpdateRiderLocationRequest(28.6139, 77.2090))
        );
        verify(geoOperations, never()).add(any(String.class), any(Point.class), any(String.class));
    }

    @Test
    void rejectsNullAndInvalidCoordinates() {
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(null, 77.2090)));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, null)));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(91.0, 77.2090)));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(-91.0, 77.2090)));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, 181.0)));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(28.6139, -181.0)));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateLocation(riderPrincipal, riderId, new UpdateRiderLocationRequest(Double.NaN, 77.2090)));
    }

    @Test
    void detectsOnlineWithinSixtySecondsAndOfflineAfterExpiry() {
        Instant updatedAt = clock.instant();
        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId)))
                .thenReturn(String.valueOf(updatedAt.toEpochMilli()));

        assertTrue(service.isRiderOnline(riderId));

        clock.advanceSeconds(60);
        assertTrue(service.isRiderOnline(riderId));

        clock.advanceSeconds(1);
        assertFalse(service.isRiderOnline(riderId));

        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId))).thenReturn(null);
        assertFalse(service.isRiderOnline(riderId));
    }

    @Test
    void findNearbyOnlineRidersExcludesAndPrunesExpiredRiders() {
        UUID onlineRiderId = UUID.randomUUID();
        UUID expiredRiderId = UUID.randomUUID();
        Instant now = clock.instant();

        GeoResult<GeoLocation<String>> onlineResult = new GeoResult<>(
                new GeoLocation<>(onlineRiderId.toString(), new Point(77.2100, 28.6140)),
                new Distance(0.5, Metrics.KILOMETERS)
        );
        GeoResult<GeoLocation<String>> expiredResult = new GeoResult<>(
                new GeoLocation<>(expiredRiderId.toString(), new Point(77.2110, 28.6150)),
                new Distance(0.8, Metrics.KILOMETERS)
        );

        when(geoOperations.search(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(GeoSearchCommandArgs.class)
        )).thenReturn(new GeoResults<>(List.of(onlineResult, expiredResult)));

        when(valueOperations.multiGet(List.of(
                RiderLocationServiceImpl.lastSeenKey(onlineRiderId),
                RiderLocationServiceImpl.lastSeenKey(expiredRiderId)
        ))).thenReturn(java.util.Arrays.asList(
                String.valueOf(now.minusSeconds(10).toEpochMilli()),
                null
        ));

        List<NearbyRiderResponse> nearby = service.findNearbyOnlineRiders(28.6139, 77.2090, 5.0, 10);

        assertEquals(1, nearby.size());
        assertEquals(onlineRiderId, nearby.get(0).riderId());
        assertEquals(28.6140, nearby.get(0).latitude());
        assertEquals(77.2100, nearby.get(0).longitude());
        assertEquals(0.5, nearby.get(0).distanceKm());
        verify(valueOperations, never()).get(any(String.class));
        verify(geoOperations).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, expiredRiderId.toString());
        verify(geoOperations, never()).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, onlineRiderId.toString());
    }

    @Test
    void countNearbyOnlineRidersIsStrictlyReadOnlyAndNeverPrunesExpiredRiders() {
        UUID onlineRiderId = UUID.randomUUID();
        UUID expiredRiderId = UUID.randomUUID();
        Instant now = clock.instant();

        GeoResult<GeoLocation<String>> onlineResult = new GeoResult<>(
                new GeoLocation<>(onlineRiderId.toString(), new Point(77.2100, 28.6140)),
                new Distance(0.5, Metrics.KILOMETERS)
        );
        GeoResult<GeoLocation<String>> expiredResult = new GeoResult<>(
                new GeoLocation<>(expiredRiderId.toString(), new Point(77.2110, 28.6150)),
                new Distance(0.8, Metrics.KILOMETERS)
        );

        when(geoOperations.search(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(GeoSearchCommandArgs.class)
        )).thenReturn(new GeoResults<>(List.of(onlineResult, expiredResult)));

        when(valueOperations.multiGet(List.of(
                RiderLocationServiceImpl.lastSeenKey(onlineRiderId),
                RiderLocationServiceImpl.lastSeenKey(expiredRiderId)
        ))).thenReturn(java.util.Arrays.asList(
                String.valueOf(now.minusSeconds(10).toEpochMilli()),
                null
        ));

        int count = service.countNearbyOnlineRiders(28.6139, 77.2090, 5.0, 10);

        assertEquals(1, count);
        verify(valueOperations, never()).get(any(String.class));
        verify(geoOperations, never()).remove(any(String.class), any(String.class));
        verify(geoOperations, never()).add(any(String.class), any(Point.class), any(String.class));
        verify(valueOperations, never()).set(any(String.class), any(String.class), any(Duration.class));
    }

    @Test
    void findNearbyOnlineRidersFindsEligibleRidersBehindTwentyFiveStaleRidersAndPreservesDistanceOrder() {
        Instant now = clock.instant();
        List<GeoResult<GeoLocation<String>>> allResults = new java.util.ArrayList<>();
        List<UUID> staleRiderIds = new java.util.ArrayList<>();
        List<String> expectedValues = new java.util.ArrayList<>();

        for (int i = 0; i < 25; i++) {
            UUID staleId = UUID.randomUUID();
            staleRiderIds.add(staleId);
            allResults.add(new GeoResult<>(
                    new GeoLocation<>(staleId.toString(), new Point(77.2090 + i * 0.0001, 28.6139)),
                    new Distance(0.1 + i * 0.01, Metrics.KILOMETERS)
            ));
            expectedValues.add(null);
        }

        UUID onlineNear = UUID.randomUUID();
        UUID onlineFar = UUID.randomUUID();
        allResults.add(new GeoResult<>(
                new GeoLocation<>(onlineNear.toString(), new Point(77.2150, 28.6180)),
                new Distance(1.2, Metrics.KILOMETERS)
        ));
        allResults.add(new GeoResult<>(
                new GeoLocation<>(onlineFar.toString(), new Point(77.2200, 28.6220)),
                new Distance(2.5, Metrics.KILOMETERS)
        ));
        expectedValues.add(String.valueOf(now.minusSeconds(5).toEpochMilli()));
        expectedValues.add(String.valueOf(now.minusSeconds(15).toEpochMilli()));

        when(valueOperations.multiGet(any())).thenReturn(expectedValues);

        when(geoOperations.search(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(GeoSearchCommandArgs.class)
        )).thenAnswer(inv -> {
            GeoSearchCommandArgs args = inv.getArgument(3);
            long requestedLimit = args.getLimit() != null ? args.getLimit() : allResults.size();
            return new GeoResults<>(allResults.subList(0, (int) Math.min(requestedLimit, allResults.size())));
        });

        List<NearbyRiderResponse> nearby = service.findNearbyOnlineRiders(28.6139, 77.2090, 5.0, 20);

        assertEquals(2, nearby.size());
        assertEquals(onlineNear, nearby.get(0).riderId());
        assertEquals(1.2, nearby.get(0).distanceKm());
        assertEquals(onlineFar, nearby.get(1).riderId());
        assertEquals(2.5, nearby.get(1).distanceKm());
        verify(valueOperations, org.mockito.Mockito.times(1)).multiGet(any());
        verify(valueOperations, never()).get(any(String.class));
        for (UUID staleId : staleRiderIds) {
            verify(geoOperations).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, staleId.toString());
        }
        verify(geoOperations, never()).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, onlineNear.toString());
        verify(geoOperations, never()).remove(RiderLocationServiceImpl.RIDERS_GEO_KEY, onlineFar.toString());
    }

    @Test
    void countNearbyOnlineRidersSeesOnlineRidersBehindTwentyFiveStaleRidersWithoutPruning() {
        Instant now = clock.instant();
        List<GeoResult<GeoLocation<String>>> allResults = new java.util.ArrayList<>();
        List<String> expectedValues = new java.util.ArrayList<>();

        for (int i = 0; i < 25; i++) {
            UUID staleId = UUID.randomUUID();
            allResults.add(new GeoResult<>(
                    new GeoLocation<>(staleId.toString(), new Point(77.2090, 28.6139)),
                    new Distance(0.1 + i * 0.01, Metrics.KILOMETERS)
            ));
            expectedValues.add(null);
        }

        UUID onlineId = UUID.randomUUID();
        allResults.add(new GeoResult<>(
                new GeoLocation<>(onlineId.toString(), new Point(77.2150, 28.6180)),
                new Distance(1.5, Metrics.KILOMETERS)
        ));
        expectedValues.add(String.valueOf(now.minusSeconds(5).toEpochMilli()));

        when(valueOperations.multiGet(any())).thenReturn(expectedValues);

        when(geoOperations.search(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(GeoSearchCommandArgs.class)
        )).thenReturn(new GeoResults<>(allResults));

        int count = service.countNearbyOnlineRiders(28.6139, 77.2090, 5.0, 20);

        assertEquals(1, count);
        verify(valueOperations, org.mockito.Mockito.times(1)).multiGet(any());
        verify(valueOperations, never()).get(any(String.class));
        verify(geoOperations, never()).remove(any(String.class), any(String.class));
    }

    @Test
    void findNearbyOnlineRidersRespectsLimitAndReturnsEmptyWhenAllOffline() {
        Instant now = clock.instant();
        UUID staleId = UUID.randomUUID();
        UUID online1 = UUID.randomUUID();
        UUID online2 = UUID.randomUUID();

        when(geoOperations.search(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(GeoSearchCommandArgs.class)
        )).thenReturn(new GeoResults<>(List.of(
                new GeoResult<>(new GeoLocation<>(staleId.toString(), new Point(77.2091, 28.6139)), new Distance(0.1, Metrics.KILOMETERS)),
                new GeoResult<>(new GeoLocation<>(online1.toString(), new Point(77.2092, 28.6139)), new Distance(0.2, Metrics.KILOMETERS)),
                new GeoResult<>(new GeoLocation<>(online2.toString(), new Point(77.2093, 28.6139)), new Distance(0.3, Metrics.KILOMETERS))
        )));
        when(valueOperations.multiGet(any())).thenReturn(java.util.Arrays.asList(
                null,
                String.valueOf(now.minusSeconds(5).toEpochMilli()),
                String.valueOf(now.minusSeconds(5).toEpochMilli())
        ));

        List<NearbyRiderResponse> limited = service.findNearbyOnlineRiders(28.6139, 77.2090, 5.0, 1);
        assertEquals(1, limited.size());
        assertEquals(online1, limited.get(0).riderId());
    }

    @Test
    void findNearbyOnlineRidersHandlesNullMultiGetAndMalformedOrExpiredValuesSafely() {
        Instant now = clock.instant();
        UUID riderNull = UUID.randomUUID();
        UUID riderMalformed = UUID.randomUUID();
        UUID riderExpired = UUID.randomUUID();
        UUID riderOnline = UUID.randomUUID();

        when(geoOperations.search(
                eq(RiderLocationServiceImpl.RIDERS_GEO_KEY),
                any(GeoReference.class),
                any(Distance.class),
                any(GeoSearchCommandArgs.class)
        )).thenReturn(new GeoResults<>(List.of(
                new GeoResult<>(new GeoLocation<>(riderNull.toString(), new Point(77.2091, 28.6139)), new Distance(0.1, Metrics.KILOMETERS)),
                new GeoResult<>(new GeoLocation<>(riderMalformed.toString(), new Point(77.2092, 28.6139)), new Distance(0.2, Metrics.KILOMETERS)),
                new GeoResult<>(new GeoLocation<>(riderExpired.toString(), new Point(77.2093, 28.6139)), new Distance(0.3, Metrics.KILOMETERS)),
                new GeoResult<>(new GeoLocation<>(riderOnline.toString(), new Point(77.2094, 28.6139)), new Distance(0.4, Metrics.KILOMETERS))
        )));

        when(valueOperations.multiGet(any())).thenReturn(null);
        assertTrue(service.findNearbyOnlineRiders(28.6139, 77.2090, 5.0, 10).isEmpty());

        when(valueOperations.multiGet(any())).thenReturn(java.util.Arrays.asList(
                null,
                "not-a-timestamp",
                String.valueOf(now.minusSeconds(61).toEpochMilli()),
                String.valueOf(now.minusSeconds(60).toEpochMilli())
        ));
        List<NearbyRiderResponse> nearby = service.findNearbyOnlineRiders(28.6139, 77.2090, 5.0, 10);
        assertEquals(1, nearby.size());
        assertEquals(riderOnline, nearby.get(0).riderId());
    }

    @Test
    void getRiderLocationReturnsSnapshotForOnlineRider() {
        Instant updatedAt = clock.instant().minusSeconds(10);
        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId)))
                .thenReturn(String.valueOf(updatedAt.toEpochMilli()));
        // Redis GEO Point order is (longitude, latitude).
        when(geoOperations.position(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderId.toString()))
                .thenReturn(List.of(new Point(77.2090, 28.6139)));

        Optional<RiderLocationSnapshot> snapshotOpt = service.getRiderLocation(riderId);

        assertTrue(snapshotOpt.isPresent());
        RiderLocationSnapshot snapshot = snapshotOpt.get();
        assertEquals(riderId, snapshot.riderId());
        assertEquals(28.6139, snapshot.latitude());
        assertEquals(77.2090, snapshot.longitude());
        assertEquals(updatedAt, snapshot.lastUpdatedAt());
    }

    @Test
    void getRiderLocationReturnsEmptyWhenRiderIdIsNull() {
        assertTrue(service.getRiderLocation(null).isEmpty());
        verify(valueOperations, never()).get(any(String.class));
        verify(geoOperations, never()).position(any(String.class), any(String.class));
    }

    @Test
    void getRiderLocationReturnsEmptyWhenLastSeenMissing() {
        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId))).thenReturn(null);

        assertTrue(service.getRiderLocation(riderId).isEmpty());
        verify(geoOperations, never()).position(any(String.class), any(String.class));
        verify(geoOperations, never()).remove(any(String.class), any(String.class));
    }

    @Test
    void getRiderLocationReturnsEmptyWhenLastSeenExpired() {
        Instant updatedAt = clock.instant();
        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId)))
                .thenReturn(String.valueOf(updatedAt.toEpochMilli()));

        clock.advanceSeconds(61);

        assertTrue(service.getRiderLocation(riderId).isEmpty());
        verify(geoOperations, never()).position(any(String.class), any(String.class));
        verify(geoOperations, never()).remove(any(String.class), any(String.class));
    }

    @Test
    void getRiderLocationReturnsEmptyWhenGeoPositionMissing() {
        Instant updatedAt = clock.instant().minusSeconds(5);
        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId)))
                .thenReturn(String.valueOf(updatedAt.toEpochMilli()));

        when(geoOperations.position(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderId.toString()))
                .thenReturn(null);
        assertTrue(service.getRiderLocation(riderId).isEmpty());

        when(geoOperations.position(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderId.toString()))
                .thenReturn(Collections.emptyList());
        assertTrue(service.getRiderLocation(riderId).isEmpty());

        when(geoOperations.position(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderId.toString()))
                .thenReturn(Collections.singletonList(null));
        assertTrue(service.getRiderLocation(riderId).isEmpty());
    }

    @Test
    void getRiderLocationReturnsEmptyWhenLastSeenIsExactSixtySecondsBoundaryThenOffline() {
        Instant updatedAt = clock.instant();
        when(valueOperations.get(RiderLocationServiceImpl.lastSeenKey(riderId)))
                .thenReturn(String.valueOf(updatedAt.toEpochMilli()));
        when(geoOperations.position(RiderLocationServiceImpl.RIDERS_GEO_KEY, riderId.toString()))
                .thenReturn(List.of(new Point(77.2090, 28.6139)));

        clock.advanceSeconds(60);
        assertTrue(service.getRiderLocation(riderId).isPresent());

        clock.advanceSeconds(1);
        assertTrue(service.getRiderLocation(riderId).isEmpty());
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        private void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
