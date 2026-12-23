package com.tomatolive.modules.tracking.service;

import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.dto.RiderCoordinateDto;
import com.tomatolive.security.CustomUserDetails;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds authorized {@link OrderTrackingSnapshot} instances from PostgreSQL order data
 * and Redis live rider location state without persisting GPS history.
 */
@Service
public class OrderTrackingServiceImpl implements OrderTrackingService {

    private static final String ROLE_CUSTOMER = "ROLE_CUSTOMER";
    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    private final OrderRepository orderRepository;
    private final RestaurantLocationRepository restaurantLocationRepository;
    private final RiderLocationService riderLocationService;
    private final EtaCalculator etaCalculator;
    private final Clock clock;

    @Autowired
    public OrderTrackingServiceImpl(
            OrderRepository orderRepository,
            RestaurantLocationRepository restaurantLocationRepository,
            RiderLocationService riderLocationService,
            EtaCalculator etaCalculator
    ) {
        this(orderRepository, restaurantLocationRepository, riderLocationService, etaCalculator, Clock.systemUTC());
    }

    public OrderTrackingServiceImpl(
            OrderRepository orderRepository,
            RestaurantLocationRepository restaurantLocationRepository,
            RiderLocationService riderLocationService,
            EtaCalculator etaCalculator,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.restaurantLocationRepository = restaurantLocationRepository;
        this.riderLocationService = riderLocationService;
        this.etaCalculator = etaCalculator;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public OrderTrackingSnapshot getTrackingSnapshot(CustomUserDetails actor, UUID orderId) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated principal is required.");
        }
        boolean isAdmin = hasRole(actor, ROLE_ADMIN);
        boolean isCustomer = hasRole(actor, ROLE_CUSTOMER);
        if (!isAdmin && !isCustomer) {
            throw new AccessDeniedException("Only the owning customer or an admin can track an order.");
        }
        if (orderId == null) {
            throw new IllegalArgumentException("Order ID must not be null.");
        }

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (!isAdmin && !actor.getUserId().equals(order.getCustomerId())) {
            throw new AccessDeniedException("You do not have permission to track this order.");
        }

        LocationPointDto restaurantLocation = restaurantLocationRepository.findById(order.getRestaurantId())
                .map(location -> new LocationPointDto(location.getLatitude(), location.getLongitude()))
                .orElse(null);

        LocationPointDto deliveryLocation = toLocationPoint(order.getDeliveryLatitude(), order.getDeliveryLongitude());

        OrderStatus status = order.getStatus();
        UUID assignedRiderId = order.getAssignedRiderId();
        boolean shouldLookupRider = assignedRiderId != null
                && (status == OrderStatus.READY || status == OrderStatus.PICKED_UP);

        boolean riderOnline = false;
        RiderCoordinateDto riderLocation = null;
        if (shouldLookupRider) {
            Optional<RiderLocationSnapshot> snapshotOpt = riderLocationService.getRiderLocation(assignedRiderId);
            if (snapshotOpt.isPresent()) {
                RiderLocationSnapshot live = snapshotOpt.get();
                riderOnline = true;
                riderLocation = new RiderCoordinateDto(live.latitude(), live.longitude(), live.lastUpdatedAt());
            }
        }

        EtaInfoDto eta = etaCalculator.calculate(
                status,
                assignedRiderId,
                riderOnline,
                riderLocation,
                restaurantLocation,
                deliveryLocation
        );

        Instant now = clock.instant();
        // Order.updatedAt is stored as LocalDateTime set via LocalDateTime.now() (JVM default zone).
        Instant updatedAt = order.getUpdatedAt() != null
                ? order.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant()
                : now;

        return new OrderTrackingSnapshot(
                order.getId(),
                status,
                assignedRiderId,
                riderOnline,
                riderLocation,
                restaurantLocation,
                deliveryLocation,
                eta,
                updatedAt,
                now,
                0L
        );
    }

    private LocationPointDto toLocationPoint(Double latitude, Double longitude) {
        if (latitude == null || longitude == null) {
            return null;
        }
        return new LocationPointDto(latitude, longitude);
    }

    private boolean hasRole(CustomUserDetails user, String roleAuthority) {
        return user.getAuthorities().stream()
                .anyMatch(authority -> roleAuthority.equals(authority.getAuthority()));
    }
}
