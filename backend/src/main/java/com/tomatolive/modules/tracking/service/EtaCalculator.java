package com.tomatolive.modules.tracking.service;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.RiderCoordinateDto;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Stateless ETA estimator using Haversine great-circle distance scaled by a configurable
 * road factor and average urban delivery speed.
 */
@Service
public class EtaCalculator {

    public static final String METHOD_HAVERSINE = "HAVERSINE_ESTIMATE";
    private static final double EARTH_RADIUS_KM = 6371.0;

    private final TrackingProperties properties;

    public EtaCalculator(TrackingProperties properties) {
        this.properties = properties;
    }

    /**
     * Computes ETA details for the given order state without fabricating values when required
     * coordinates or live rider presence are unavailable.
     */
    public EtaInfoDto calculate(
            OrderStatus status,
            UUID assignedRiderId,
            boolean riderOnline,
            RiderCoordinateDto riderLocation,
            LocationPointDto restaurantLocation,
            LocationPointDto deliveryLocation
    ) {
        if (status == null) {
            return new EtaInfoDto(null, null, EtaPhase.PREPARING, null);
        }

        return switch (status) {
            case PLACED, ACCEPTED -> new EtaInfoDto(null, null, EtaPhase.PREPARING, null);
            case DELIVERED -> new EtaInfoDto(0, 0.0, EtaPhase.COMPLETED, null);
            case CANCELLED -> new EtaInfoDto(null, null, EtaPhase.CANCELLED, null);
            case READY -> calculateReadyEta(assignedRiderId, riderOnline, riderLocation, restaurantLocation, deliveryLocation);
            case PICKED_UP -> calculatePickedUpEta(assignedRiderId, riderOnline, riderLocation, deliveryLocation);
        };
    }

    /**
     * Computes great-circle distance in kilometres between two WGS-84 coordinates using Haversine.
     */
    public double haversineDistanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double rLat1 = Math.toRadians(lat1);
        double rLat2 = Math.toRadians(lat2);

        double sinLat = Math.sin(dLat / 2.0);
        double sinLon = Math.sin(dLon / 2.0);
        double a = sinLat * sinLat + Math.cos(rLat1) * Math.cos(rLat2) * sinLon * sinLon;
        double clamped = Math.min(1.0, Math.max(0.0, a));
        double c = 2.0 * Math.atan2(Math.sqrt(clamped), Math.sqrt(1.0 - clamped));

        return EARTH_RADIUS_KM * c;
    }

    private EtaInfoDto calculateReadyEta(
            UUID assignedRiderId,
            boolean riderOnline,
            RiderCoordinateDto riderLocation,
            LocationPointDto restaurantLocation,
            LocationPointDto deliveryLocation
    ) {
        if (assignedRiderId == null) {
            return new EtaInfoDto(null, null, EtaPhase.AWAITING_RIDER, null);
        }
        if (!riderOnline || !isValidCoordinate(riderLocation)) {
            return new EtaInfoDto(null, null, EtaPhase.RIDER_OFFLINE, null);
        }
        if (!isValidCoordinate(restaurantLocation) || !isValidCoordinate(deliveryLocation)) {
            return new EtaInfoDto(null, null, EtaPhase.TO_PICKUP, null);
        }

        double toRestaurantKm = haversineDistanceKm(
                riderLocation.latitude(),
                riderLocation.longitude(),
                restaurantLocation.latitude(),
                restaurantLocation.longitude()
        );
        double toDeliveryKm = haversineDistanceKm(
                restaurantLocation.latitude(),
                restaurantLocation.longitude(),
                deliveryLocation.latitude(),
                deliveryLocation.longitude()
        );
        double roadDistanceKm = (toRestaurantKm + toDeliveryKm) * properties.getRoadFactor();
        double rawMinutes = (roadDistanceKm / properties.getAverageSpeedKmh()) * 60.0
                + properties.getPickupBufferMinutes();
        int etaMinutes = rawMinutes <= 0.0 ? 0 : (int) Math.ceil(rawMinutes);

        return new EtaInfoDto(etaMinutes, roundToTwoDecimals(roadDistanceKm), EtaPhase.TO_PICKUP, METHOD_HAVERSINE);
    }

    private EtaInfoDto calculatePickedUpEta(
            UUID assignedRiderId,
            boolean riderOnline,
            RiderCoordinateDto riderLocation,
            LocationPointDto deliveryLocation
    ) {
        if (assignedRiderId == null) {
            return new EtaInfoDto(null, null, EtaPhase.AWAITING_RIDER, null);
        }
        if (!riderOnline || !isValidCoordinate(riderLocation)) {
            return new EtaInfoDto(null, null, EtaPhase.RIDER_OFFLINE, null);
        }
        if (!isValidCoordinate(deliveryLocation)) {
            return new EtaInfoDto(null, null, EtaPhase.TO_DESTINATION, null);
        }

        double straightDistanceKm = haversineDistanceKm(
                riderLocation.latitude(),
                riderLocation.longitude(),
                deliveryLocation.latitude(),
                deliveryLocation.longitude()
        );
        double roadDistanceKm = straightDistanceKm * properties.getRoadFactor();

        if (straightDistanceKm <= properties.getArrivalThresholdKm()) {
            return new EtaInfoDto(0, roundToTwoDecimals(roadDistanceKm), EtaPhase.TO_DESTINATION, METHOD_HAVERSINE);
        }

        double rawMinutes = (roadDistanceKm / properties.getAverageSpeedKmh()) * 60.0;
        int etaMinutes = Math.max(1, (int) Math.ceil(rawMinutes));

        return new EtaInfoDto(etaMinutes, roundToTwoDecimals(roadDistanceKm), EtaPhase.TO_DESTINATION, METHOD_HAVERSINE);
    }

    private boolean isValidCoordinate(RiderCoordinateDto point) {
        return point != null && isValidLatLon(point.latitude(), point.longitude());
    }

    private boolean isValidCoordinate(LocationPointDto point) {
        return point != null && isValidLatLon(point.latitude(), point.longitude());
    }

    private boolean isValidLatLon(double latitude, double longitude) {
        return Double.isFinite(latitude)
                && Double.isFinite(longitude)
                && latitude >= -90.0
                && latitude <= 90.0
                && longitude >= -180.0
                && longitude <= 180.0;
    }

    private double roundToTwoDecimals(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
