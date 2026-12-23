package com.tomatolive.modules.support.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.dispatch.config.DispatchProperties;
import com.tomatolive.modules.dispatch.entity.RiderOffer;
import com.tomatolive.modules.dispatch.enums.OfferStatus;
import com.tomatolive.modules.dispatch.repository.RiderOfferRepository;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.modules.tracking.service.OrderTrackingService;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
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
class SupportToolServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-23T20:00:00Z");

    @Mock
    private OrderTrackingService orderTrackingService;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private PaymentWebhookEventRepository paymentWebhookEventRepository;

    @Mock
    private RiderOfferRepository riderOfferRepository;

    @Mock
    private RiderLocationService riderLocationService;

    private SupportToolServiceImpl toolService;

    @BeforeEach
    void setUp() {
        toolService = new SupportToolServiceImpl(
                orderTrackingService,
                orderRepository,
                paymentWebhookEventRepository,
                riderOfferRepository,
                riderLocationService,
                new DispatchProperties(5.0, 20, 30, 1)
        );
    }

    private CustomUserDetails principal(UUID userId, String role) {
        return new CustomUserDetails(
                userId,
                role.toLowerCase() + "@example.com",
                "bcrypt-hash",
                List.of(new SimpleGrantedAuthority(role))
        );
    }

    private OrderTrackingSnapshot readyUnassignedSnapshot(UUID orderId, LocationPointDto restaurantLocation) {
        return new OrderTrackingSnapshot(
                orderId,
                OrderStatus.READY,
                null,
                false,
                null,
                restaurantLocation,
                new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(null, null, EtaPhase.AWAITING_RIDER, null),
                NOW,
                NOW,
                0L
        );
    }

    @Test
    void enforcesOwnershipBeforeAccessingPaymentDispatchOrRedisTools() {
        UUID otherCustomerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        CustomUserDetails otherCustomer = principal(otherCustomerId, "ROLE_CUSTOMER");

        when(orderTrackingService.getTrackingSnapshot(otherCustomer, orderId))
                .thenThrow(new AccessDeniedException("You do not have permission to track this order."));

        assertThrows(AccessDeniedException.class, () -> toolService.getOrderTrackingSnapshot(otherCustomer, orderId));
        assertThrows(AccessDeniedException.class, () -> toolService.getOrderPaymentStatus(otherCustomer, orderId));
        assertThrows(AccessDeniedException.class, () -> toolService.getOrderDispatchAttempts(otherCustomer, orderId));
        assertThrows(AccessDeniedException.class, () -> toolService.checkNearbyOnlineRiders(otherCustomer, orderId));
        assertThrows(AccessDeniedException.class, () -> toolService.collectOrderDiagnostics(otherCustomer, orderId));

        verifyNoInteractions(orderRepository, paymentWebhookEventRepository, riderOfferRepository, riderLocationService);
    }

    @Test
    void adminCanCollectReadOnlyDiagnosticsWithoutMutatingStateOrLeakingRiderIds() {
        UUID adminId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        CustomUserDetails admin = principal(adminId, "ROLE_ADMIN");

        OrderTrackingSnapshot snapshot = readyUnassignedSnapshot(orderId, new LocationPointDto(28.6139, 77.2090));
        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.READY,
                new BigDecimal("299.00"), "221B Baker St", 28.6319, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PAID);

        LocalDateTime paidTime = LocalDateTime.ofInstant(NOW.minusSeconds(900), ZoneOffset.UTC);
        PaymentWebhookEvent paidEvent = new PaymentWebhookEvent(
                "evt_1", "payment.succeeded", orderId, new BigDecimal("299.00"),
                WebhookProcessingStatus.PROCESSED, paidTime, paidTime
        );

        LocalDateTime expTime = LocalDateTime.ofInstant(NOW.minusSeconds(120), ZoneOffset.UTC);
        RiderOffer expiredOffer = new RiderOffer(orderId, UUID.randomUUID(), OfferStatus.EXPIRED, 1.5, expTime);
        RiderOffer rejectedOffer = new RiderOffer(orderId, UUID.randomUUID(), OfferStatus.REJECTED, 2.0, expTime);
        RiderOffer pendingOffer = new RiderOffer(orderId, UUID.randomUUID(), OfferStatus.PENDING, 2.2,
                LocalDateTime.ofInstant(NOW.plusSeconds(30), ZoneOffset.UTC));

        when(orderTrackingService.getTrackingSnapshot(admin, orderId)).thenReturn(snapshot);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(paymentWebhookEventRepository.findByOrderIdOrderByReceivedAtDesc(orderId)).thenReturn(List.of(paidEvent));
        when(riderOfferRepository.findByOrderId(orderId)).thenReturn(List.of(expiredOffer, rejectedOffer, pendingOffer));
        when(riderLocationService.countNearbyOnlineRiders(28.6139, 77.2090, 5.0, 20)).thenReturn(1);

        OrderDiagnostics diagnostics = toolService.collectOrderDiagnostics(admin, orderId);

        assertEquals(PaymentStatus.PAID, diagnostics.payment().paymentStatus());
        assertEquals(paidTime.toInstant(ZoneOffset.UTC), diagnostics.payment().verifiedPaidAcceptedAt());
        assertEquals(3, diagnostics.dispatch().totalOffers());
        assertEquals(1, diagnostics.dispatch().pendingOffers());
        assertEquals(1, diagnostics.dispatch().rejectedOffers());
        assertEquals(1, diagnostics.dispatch().expiredOffers());
        assertEquals(0, diagnostics.dispatch().acceptedOffers());
        assertTrue(diagnostics.dispatch().restaurantLocationConfigured());

        assertTrue(diagnostics.nearbyRiders().checked());
        assertEquals(1, diagnostics.nearbyRiders().onlineRiderCount());
        // Uses strictly read-only count method, never mutating findNearbyOnlineRiders().
        verify(riderLocationService, never()).findNearbyOnlineRiders(any(Double.class), any(Double.class), any(Double.class), any(Integer.class));

        // Never infer pickedUpAt from Order.updatedAt.
        assertNull(diagnostics.verifiedPickedUpAt());

        assertEquals(List.of(
                SupportToolService.TOOL_TRACKING_SNAPSHOT,
                SupportToolService.TOOL_PAYMENT_STATUS,
                SupportToolService.TOOL_DISPATCH_ATTEMPTS,
                SupportToolService.TOOL_NEARBY_ONLINE_RIDERS
        ), diagnostics.toolsUsed());

        // Confirm strictly read-only repository usage.
        verify(orderRepository, never()).save(any());
        verify(orderRepository, never()).saveAndFlush(any());
        verify(paymentWebhookEventRepository, never()).save(any());
        verify(paymentWebhookEventRepository, never()).saveAndFlush(any());
        verify(riderOfferRepository, never()).save(any());
        verify(riderOfferRepository, never()).saveAndFlush(any());
    }

    @Test
    void skipsNearbyRiderSearchWhenRestaurantLocationMissingOrOrderAlreadyAssigned() {
        UUID customerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        CustomUserDetails customer = principal(customerId, "ROLE_CUSTOMER");

        when(orderTrackingService.getTrackingSnapshot(customer, orderId))
                .thenReturn(readyUnassignedSnapshot(orderId, null));
        NearbyRiderAvailability missingLocation = toolService.checkNearbyOnlineRiders(customer, orderId);
        assertFalse(missingLocation.checked());
        assertNull(missingLocation.onlineRiderCount());

        OrderTrackingSnapshot assigned = new OrderTrackingSnapshot(
                orderId, OrderStatus.READY, UUID.randomUUID(), true, null,
                new LocationPointDto(28.6139, 77.2090), new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(10, 2.0, EtaPhase.TO_PICKUP, "HAVERSINE_ESTIMATE"), NOW, NOW, 0L
        );
        when(orderTrackingService.getTrackingSnapshot(customer, orderId)).thenReturn(assigned);
        NearbyRiderAvailability alreadyAssigned = toolService.checkNearbyOnlineRiders(customer, orderId);
        assertFalse(alreadyAssigned.checked());
        assertNull(alreadyAssigned.onlineRiderCount());

        verifyNoInteractions(riderLocationService);
    }

    @Test
    void dispatchToolExtractsVerifiedRiderAcceptedTimestampFromAcceptedOffer() {
        UUID customerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        CustomUserDetails customer = principal(customerId, "ROLE_CUSTOMER");
        LocalDateTime acceptedAt = LocalDateTime.ofInstant(NOW.minusSeconds(300), ZoneOffset.UTC);

        RiderOffer acceptedOffer = new RiderOffer(orderId, riderId, OfferStatus.ACCEPTED, 0.8, acceptedAt.plusSeconds(30));
        acceptedOffer.setRespondedAt(acceptedAt);

        when(orderTrackingService.getTrackingSnapshot(customer, orderId))
                .thenReturn(new OrderTrackingSnapshot(
                        orderId, OrderStatus.READY, riderId, true, null,
                        new LocationPointDto(28.6139, 77.2090), new LocationPointDto(28.6319, 77.2090),
                        new EtaInfoDto(10, 2.0, EtaPhase.TO_PICKUP, "HAVERSINE_ESTIMATE"), NOW, NOW, 0L
                ));
        when(riderOfferRepository.findByOrderId(orderId)).thenReturn(List.of(acceptedOffer));

        DispatchDiagnostics dispatch = toolService.getOrderDispatchAttempts(customer, orderId);
        assertEquals(1, dispatch.acceptedOffers());
        assertEquals(acceptedAt.toInstant(ZoneOffset.UTC), dispatch.verifiedRiderAcceptedAt());
    }

    @Test
    void paymentToolHandlesOrdersWithNoWebhookEvents() {
        UUID customerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        CustomUserDetails customer = principal(customerId, "ROLE_CUSTOMER");

        Order order = new Order(customerId, UUID.randomUUID(), OrderStatus.PLACED,
                new BigDecimal("299.00"), "221B Baker St", 28.6319, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PENDING);

        when(orderTrackingService.getTrackingSnapshot(customer, orderId))
                .thenReturn(new OrderTrackingSnapshot(
                        orderId, OrderStatus.PLACED, null, false, null, null,
                        new LocationPointDto(28.6319, 77.2090),
                        new EtaInfoDto(null, null, EtaPhase.PREPARING, null), NOW, NOW, 0L
                ));
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(paymentWebhookEventRepository.findByOrderIdOrderByReceivedAtDesc(orderId)).thenReturn(List.of());

        PaymentDiagnostics payment = toolService.getOrderPaymentStatus(customer, orderId);
        assertEquals(PaymentStatus.PENDING, payment.paymentStatus());
        assertEquals(0, payment.webhookEventCount());
        assertNull(payment.verifiedPaidAcceptedAt());
    }
}
