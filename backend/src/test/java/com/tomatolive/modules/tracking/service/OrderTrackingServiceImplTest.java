package com.tomatolive.modules.tracking.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.restaurant.entity.RestaurantLocation;
import com.tomatolive.modules.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.modules.rider.dto.RiderLocationSnapshot;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(MockitoExtension.class)
class OrderTrackingServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-23T18:30:00Z");

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private RestaurantLocationRepository restaurantLocationRepository;

    @Mock
    private RiderLocationService riderLocationService;

    private OrderTrackingServiceImpl service;

    @BeforeEach
    void setUp() {
        TrackingProperties properties = new TrackingProperties(1.3, 25.0, 2, 0.1, 1800000L, 15000L, 10000L);
        EtaCalculator etaCalculator = new EtaCalculator(properties);
        service = new OrderTrackingServiceImpl(
                orderRepository,
                restaurantLocationRepository,
                riderLocationService,
                etaCalculator,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void owningCustomerGetsLiveSnapshotWithRiderCoordinatesAndEta() {
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        Order order = sampleOrder(orderId, customerId, restaurantId, riderId, OrderStatus.PICKED_UP);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, 28.6139, 77.2090)));
        when(riderLocationService.getRiderLocation(riderId))
                .thenReturn(Optional.of(new RiderLocationSnapshot(riderId, 28.6200, 77.2090, NOW.minusSeconds(5))));

        OrderTrackingSnapshot snapshot = service.getTrackingSnapshot(principal(customerId, "ROLE_CUSTOMER"), orderId);

        assertEquals(orderId, snapshot.orderId());
        assertEquals(OrderStatus.PICKED_UP, snapshot.status());
        assertEquals(riderId, snapshot.assignedRiderId());
        assertTrue(snapshot.riderOnline());
        assertNotNull(snapshot.riderLocation());
        assertEquals(28.6200, snapshot.riderLocation().latitude());
        assertEquals(NOW.minusSeconds(5), snapshot.riderLocation().lastUpdatedAt());
        assertEquals(EtaPhase.TO_DESTINATION, snapshot.eta().etaPhase());
        assertNotNull(snapshot.eta().etaMinutes());
        assertEquals(NOW, snapshot.emittedAt());
        assertEquals(0L, snapshot.sequence());
    }

    @Test
    void adminCanTrackAnyCustomersOrder() {
        UUID customerId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        Order order = sampleOrder(orderId, customerId, restaurantId, null, OrderStatus.READY);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantLocation(restaurantId, 28.6139, 77.2090)));

        OrderTrackingSnapshot snapshot = service.getTrackingSnapshot(principal(adminId, "ROLE_ADMIN"), orderId);

        assertEquals(orderId, snapshot.orderId());
        assertEquals(EtaPhase.AWAITING_RIDER, snapshot.eta().etaPhase());
        assertNull(snapshot.eta().etaMinutes());
        assertFalse(snapshot.riderOnline());
        verifyNoInteractions(riderLocationService);
    }

    @Test
    void nonOwningCustomerIsDenied() {
        UUID ownerId = UUID.randomUUID();
        UUID otherCustomerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        Order order = sampleOrder(orderId, ownerId, UUID.randomUUID(), null, OrderStatus.PLACED);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        assertThrows(
                AccessDeniedException.class,
                () -> service.getTrackingSnapshot(principal(otherCustomerId, "ROLE_CUSTOMER"), orderId)
        );
        verifyNoInteractions(restaurantLocationRepository, riderLocationService);
    }

    @Test
    void restaurantAndRiderRolesAreDeniedWithoutQueryingOrder() {
        UUID orderId = UUID.randomUUID();
        assertThrows(
                AccessDeniedException.class,
                () -> service.getTrackingSnapshot(principal(UUID.randomUUID(), "ROLE_RESTAURANT"), orderId)
        );
        assertThrows(
                AccessDeniedException.class,
                () -> service.getTrackingSnapshot(principal(UUID.randomUUID(), "ROLE_RIDER"), orderId)
        );
        verifyNoInteractions(orderRepository, restaurantLocationRepository, riderLocationService);
    }

    @Test
    void missingOrderThrowsOrderNotFound() {
        UUID orderId = UUID.randomUUID();
        when(orderRepository.findById(orderId)).thenReturn(Optional.empty());

        assertThrows(
                OrderNotFoundException.class,
                () -> service.getTrackingSnapshot(principal(UUID.randomUUID(), "ROLE_CUSTOMER"), orderId)
        );
    }

    @Test
    void expiredOrOfflineRiderReturnsNoCoordinatesAndOfflineEta() {
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        Order order = sampleOrder(orderId, customerId, restaurantId, riderId, OrderStatus.PICKED_UP);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.empty());
        when(riderLocationService.getRiderLocation(riderId)).thenReturn(Optional.empty());

        OrderTrackingSnapshot snapshot = service.getTrackingSnapshot(principal(customerId, "ROLE_CUSTOMER"), orderId);

        assertFalse(snapshot.riderOnline());
        assertNull(snapshot.riderLocation());
        assertNull(snapshot.restaurantLocation());
        assertEquals(EtaPhase.RIDER_OFFLINE, snapshot.eta().etaPhase());
        assertNull(snapshot.eta().etaMinutes());
    }

    @Test
    void nonTrackableAndTerminalStatusesSkipRiderLocationLookup() {
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        for (OrderStatus status : new OrderStatus[]{
                OrderStatus.PLACED,
                OrderStatus.ACCEPTED,
                OrderStatus.DELIVERED,
                OrderStatus.CANCELLED
        }) {
            UUID orderId = UUID.randomUUID();
            when(orderRepository.findById(orderId))
                    .thenReturn(Optional.of(sampleOrder(orderId, customerId, restaurantId, riderId, status)));
            when(restaurantLocationRepository.findById(restaurantId)).thenReturn(Optional.empty());

            OrderTrackingSnapshot snapshot = service.getTrackingSnapshot(principal(customerId, "ROLE_CUSTOMER"), orderId);
            assertFalse(snapshot.riderOnline());
            assertNull(snapshot.riderLocation());
        }

        verifyNoInteractions(riderLocationService);
    }

    private Order sampleOrder(UUID orderId, UUID customerId, UUID restaurantId, UUID riderId, OrderStatus status) {
        Order order = new Order(customerId, restaurantId, status, new BigDecimal("200.00"),
                "221B Baker St", 28.6319, 77.2090);
        order.setId(orderId);
        order.setAssignedRiderId(riderId);
        order.setUpdatedAt(LocalDateTime.now());
        return order;
    }

    private CustomUserDetails principal(UUID userId, String role) {
        return new CustomUserDetails(
                userId,
                role.toLowerCase() + "@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority(role))
        );
    }
}
