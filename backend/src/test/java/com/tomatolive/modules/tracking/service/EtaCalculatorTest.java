package com.tomatolive.modules.tracking.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.RiderCoordinateDto;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EtaCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-12-23T18:30:00Z");
    private static final LocationPointDto RESTAURANT = new LocationPointDto(28.6139, 77.2090);
    private static final LocationPointDto DELIVERY = new LocationPointDto(28.6319, 77.2090); // ~2.00 km north

    private TrackingProperties properties;
    private EtaCalculator calculator;

    @BeforeEach
    void setUp() {
        properties = new TrackingProperties(1.3, 25.0, 2, 0.1, 1800000L, 15000L, 10000L);
        calculator = new EtaCalculator(properties);
    }

    @Test
    void haversineReturnsZeroForSamePointAndAccurateDistanceForKnownPoints() {
        assertEquals(0.0, calculator.haversineDistanceKm(28.6139, 77.2090, 28.6139, 77.2090), 1e-9);

        // ~1 degree latitude is ~111.19 km.
        double oneDegreeKm = calculator.haversineDistanceKm(0.0, 0.0, 1.0, 0.0);
        assertEquals(111.19, oneDegreeKm, 0.2);
    }

    @Test
    void placedAndAcceptedReturnPreparingWithNullEta() {
        for (OrderStatus status : new OrderStatus[]{OrderStatus.PLACED, OrderStatus.ACCEPTED}) {
            EtaInfoDto eta = calculator.calculate(status, null, false, null, RESTAURANT, DELIVERY);
            assertEquals(EtaPhase.PREPARING, eta.etaPhase());
            assertNull(eta.etaMinutes());
            assertNull(eta.distanceKm());
            assertNull(eta.method());
        }
    }

    @Test
    void readyWithoutAssignedRiderReturnsAwaitingRiderWithNullEta() {
        EtaInfoDto eta = calculator.calculate(OrderStatus.READY, null, false, null, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.AWAITING_RIDER, eta.etaPhase());
        assertNull(eta.etaMinutes());
        assertNull(eta.distanceKm());
    }

    @Test
    void readyWithOnlineRiderCalculatesTwoLegEtaWithRoadFactorAndPickupBuffer() {
        UUID riderId = UUID.randomUUID();
        // ~1.00 km south of restaurant
        RiderCoordinateDto rider = new RiderCoordinateDto(28.6049, 77.2090, NOW);

        EtaInfoDto eta = calculator.calculate(OrderStatus.READY, riderId, true, rider, RESTAURANT, DELIVERY);

        double expectedStraight = calculator.haversineDistanceKm(rider.latitude(), rider.longitude(), RESTAURANT.latitude(), RESTAURANT.longitude())
                + calculator.haversineDistanceKm(RESTAURANT.latitude(), RESTAURANT.longitude(), DELIVERY.latitude(), DELIVERY.longitude());
        double expectedRoad = expectedStraight * 1.3;
        int expectedMinutes = (int) Math.ceil((expectedRoad / 25.0) * 60.0 + 2);

        assertEquals(EtaPhase.TO_PICKUP, eta.etaPhase());
        assertEquals(expectedMinutes, eta.etaMinutes());
        assertEquals(Math.round(expectedRoad * 100.0) / 100.0, eta.distanceKm());
        assertEquals(EtaCalculator.METHOD_HAVERSINE, eta.method());
    }

    @Test
    void readyWithMissingRestaurantOrDeliveryCoordinatesReturnsNullEta() {
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto rider = new RiderCoordinateDto(28.6049, 77.2090, NOW);

        EtaInfoDto missingRestaurant = calculator.calculate(OrderStatus.READY, riderId, true, rider, null, DELIVERY);
        assertEquals(EtaPhase.TO_PICKUP, missingRestaurant.etaPhase());
        assertNull(missingRestaurant.etaMinutes());
        assertNull(missingRestaurant.distanceKm());
        assertNull(missingRestaurant.method());

        EtaInfoDto missingDelivery = calculator.calculate(OrderStatus.READY, riderId, true, rider, RESTAURANT, null);
        assertEquals(EtaPhase.TO_PICKUP, missingDelivery.etaPhase());
        assertNull(missingDelivery.etaMinutes());
        assertNull(missingDelivery.distanceKm());
    }

    @Test
    void assignedOfflineRiderReturnsRiderOfflineWithNullEta() {
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto staleCoords = new RiderCoordinateDto(28.6150, 77.2090, NOW.minusSeconds(120));

        EtaInfoDto readyOffline = calculator.calculate(OrderStatus.READY, riderId, false, staleCoords, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.RIDER_OFFLINE, readyOffline.etaPhase());
        assertNull(readyOffline.etaMinutes());
        assertNull(readyOffline.distanceKm());

        EtaInfoDto pickedUpOffline = calculator.calculate(OrderStatus.PICKED_UP, riderId, false, staleCoords, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.RIDER_OFFLINE, pickedUpOffline.etaPhase());
        assertNull(pickedUpOffline.etaMinutes());
        assertNull(pickedUpOffline.distanceKm());
    }

    @Test
    void pickedUpOnlineRiderCalculatesSingleLegEtaWithCeilingRounding() {
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto rider = new RiderCoordinateDto(28.6139, 77.2090, NOW); // ~2.00 km straight

        EtaInfoDto eta = calculator.calculate(OrderStatus.PICKED_UP, riderId, true, rider, RESTAURANT, DELIVERY);

        double expectedRoad = calculator.haversineDistanceKm(rider.latitude(), rider.longitude(), DELIVERY.latitude(), DELIVERY.longitude()) * 1.3;
        int expectedMinutes = (int) Math.ceil((expectedRoad / 25.0) * 60.0);

        assertEquals(EtaPhase.TO_DESTINATION, eta.etaPhase());
        assertEquals(expectedMinutes, eta.etaMinutes());
        assertEquals(Math.round(expectedRoad * 100.0) / 100.0, eta.distanceKm());
        assertEquals(EtaCalculator.METHOD_HAVERSINE, eta.method());
    }

    @Test
    void pickedUpWithinHundredMetresReturnsZeroMinutes() {
        UUID riderId = UUID.randomUUID();
        // ~0.0005 deg lat ≈ 55 metres
        RiderCoordinateDto nearby = new RiderCoordinateDto(DELIVERY.latitude() - 0.0005, DELIVERY.longitude(), NOW);
        assertTrue(calculator.haversineDistanceKm(nearby.latitude(), nearby.longitude(), DELIVERY.latitude(), DELIVERY.longitude()) <= 0.1);

        EtaInfoDto eta = calculator.calculate(OrderStatus.PICKED_UP, riderId, true, nearby, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.TO_DESTINATION, eta.etaPhase());
        assertEquals(0, eta.etaMinutes());
        assertNotNull(eta.distanceKm());
        assertEquals(EtaCalculator.METHOD_HAVERSINE, eta.method());
    }

    @Test
    void pickedUpSlightlyOverHundredMetresRoundsUpToOneMinute() {
        UUID riderId = UUID.randomUUID();
        // ~0.0012 deg lat ≈ 133 metres (> 100m threshold)
        RiderCoordinateDto outside = new RiderCoordinateDto(DELIVERY.latitude() - 0.0012, DELIVERY.longitude(), NOW);
        assertTrue(calculator.haversineDistanceKm(outside.latitude(), outside.longitude(), DELIVERY.latitude(), DELIVERY.longitude()) > 0.1);

        EtaInfoDto eta = calculator.calculate(OrderStatus.PICKED_UP, riderId, true, outside, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.TO_DESTINATION, eta.etaPhase());
        assertEquals(1, eta.etaMinutes());
    }

    @Test
    void pickedUpWithMissingDeliveryOrInvalidCoordinatesReturnsNullEta() {
        UUID riderId = UUID.randomUUID();
        RiderCoordinateDto rider = new RiderCoordinateDto(28.6139, 77.2090, NOW);

        EtaInfoDto missingDelivery = calculator.calculate(OrderStatus.PICKED_UP, riderId, true, rider, RESTAURANT, null);
        assertEquals(EtaPhase.TO_DESTINATION, missingDelivery.etaPhase());
        assertNull(missingDelivery.etaMinutes());

        RiderCoordinateDto nanRider = new RiderCoordinateDto(Double.NaN, 77.2090, NOW);
        EtaInfoDto invalidRider = calculator.calculate(OrderStatus.PICKED_UP, riderId, true, nanRider, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.RIDER_OFFLINE, invalidRider.etaPhase());
        assertNull(invalidRider.etaMinutes());
    }

    @Test
    void deliveredAndCancelledReturnTerminalPhases() {
        EtaInfoDto delivered = calculator.calculate(OrderStatus.DELIVERED, UUID.randomUUID(), false, null, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.COMPLETED, delivered.etaPhase());
        assertEquals(0, delivered.etaMinutes());

        EtaInfoDto cancelled = calculator.calculate(OrderStatus.CANCELLED, UUID.randomUUID(), false, null, RESTAURANT, DELIVERY);
        assertEquals(EtaPhase.CANCELLED, cancelled.etaPhase());
        assertNull(cancelled.etaMinutes());
    }
}
