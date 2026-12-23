package com.tomatolive.modules.support.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.support.config.SupportProperties;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.support.enums.DelayReason;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DelayReasonClassifierTest {

    private static final Instant NOW = Instant.parse("2026-12-23T20:00:00Z");
    private static final LocationPointDto RESTAURANT = new LocationPointDto(28.6139, 77.2090);
    private static final LocationPointDto DELIVERY = new LocationPointDto(28.6319, 77.2090);

    private DelayReasonClassifier classifier;

    @BeforeEach
    void setUp() {
        SupportProperties properties = new SupportProperties(false, "", "", "", 5000, 20, 5, 10, 30);
        classifier = new DelayReasonClassifier(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private OrderTrackingSnapshot snapshot(
            OrderStatus status,
            UUID assignedRiderId,
            boolean riderOnline,
            LocationPointDto restaurantLocation
    ) {
        return new OrderTrackingSnapshot(
                UUID.randomUUID(), status, assignedRiderId, riderOnline, null,
                restaurantLocation, DELIVERY, new EtaInfoDto(null, null, EtaPhase.PREPARING, null),
                NOW.minusSeconds(3600), NOW, 0L // Generic old updatedAt must NEVER be mistaken for exact transition time.
        );
    }

    private PaymentDiagnostics payment(PaymentStatus status, Instant verifiedPaidAcceptedAt) {
        return new PaymentDiagnostics(
                status, verifiedPaidAcceptedAt == null ? 0 : 1,
                verifiedPaidAcceptedAt == null ? null : "payment.succeeded",
                verifiedPaidAcceptedAt == null ? null : WebhookProcessingStatus.PROCESSED,
                verifiedPaidAcceptedAt, verifiedPaidAcceptedAt, List.of()
        );
    }

    private DispatchDiagnostics dispatch(int pending, int accepted, int rejected, int expired, boolean restLoc, Instant acceptedAt) {
        return new DispatchDiagnostics(pending + accepted + rejected + expired, pending, accepted, rejected, expired,
                restLoc, acceptedAt, null, List.of());
    }

    private NearbyRiderAvailability nearby(boolean checked, Integer count) {
        return new NearbyRiderAvailability(checked, count, 5.0, 20, List.of());
    }

    @Test
    void classifiesMissingDiagnosticsAsUnknown() {
        assertEquals(DelayReason.UNKNOWN, classifier.classify(null).reason());
        assertEquals(DelayReason.UNKNOWN,
                classifier.classify(new OrderDiagnostics(null, null, null, null, null, List.of())).reason());
    }

    @Test
    void classifiesTerminalOrders() {
        assertEquals(DelayReason.ORDER_CANCELLED, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.CANCELLED, null, false, RESTAURANT),
                        payment(PaymentStatus.PENDING, null), null, null, null, List.of())
        ).reason());

        assertEquals(DelayReason.ORDER_DELIVERED, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.DELIVERED, UUID.randomUUID(), false, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, null, List.of())
        ).reason());
    }

    @Test
    void classifiesPaymentPendingAndPaidPlacedOrders() {
        assertEquals(DelayReason.PAYMENT_PENDING, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PLACED, null, false, RESTAURANT),
                        payment(PaymentStatus.PENDING, null), null, null, null, List.of())
        ).reason());

        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PLACED, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, NOW.minusSeconds(60)), null, null, null, List.of())
        ).reason());

        assertEquals(DelayReason.UNKNOWN, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PLACED, null, false, RESTAURANT),
                        null, null, null, null, List.of())
        ).reason());
    }

    @Test
    void classifiesKitchenPrepDelayOnTrackOrUnknownWhenTimestampMissing() {
        // 25 min elapsed >= 20 min threshold
        DelayClassification delayed = classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.ACCEPTED, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, NOW.minusSeconds(25 * 60)), null, null, null, List.of())
        );
        assertEquals(DelayReason.KITCHEN_PREP_DELAY, delayed.reason());
        assertTrue(delayed.evidence().stream().anyMatch(e -> e.contains("elapsedSinceAcceptanceMinutes=25")));

        // 10 min elapsed < 20 min threshold
        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.ACCEPTED, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, NOW.minusSeconds(10 * 60)), null, null, null, List.of())
        ).reason());

        // Missing verified acceptance timestamp -> UNKNOWN (never infers from Order.updatedAt!)
        assertEquals(DelayReason.UNKNOWN, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.ACCEPTED, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, null, List.of())
        ).reason());
    }

    @Test
    void classifiesReadyDispatchBlockersInDeterministicPriorityOrder() {
        // Missing restaurant location beats everything else (no riders, expired offers, pending)
        assertEquals(DelayReason.MISSING_RESTAURANT_LOCATION, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, null, false, null),
                        payment(PaymentStatus.PAID, null),
                        dispatch(1, 0, 1, 1, false, null),
                        nearby(true, 0), null, List.of())
        ).reason());

        // No nearby online riders beats expired/rejected and pending offers
        assertEquals(DelayReason.NO_NEARBY_RIDERS, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(1, 0, 1, 1, true, null),
                        nearby(true, 0), null, List.of())
        ).reason());

        // Expired/rejected beats pending offer
        assertEquals(DelayReason.OFFER_EXPIRED_OR_REJECTED, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(1, 0, 0, 2, true, null),
                        nearby(true, 3), null, List.of())
        ).reason());

        // Active pending offer
        assertEquals(DelayReason.DISPATCH_IN_PROGRESS, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(1, 0, 0, 0, true, null),
                        nearby(true, 3), null, List.of())
        ).reason());

        // Unassigned READY with no offers and nearby riders available -> UNKNOWN (insufficient evidence)
        assertEquals(DelayReason.UNKNOWN, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 0, 0, 0, true, null),
                        nearby(true, 2), null, List.of())
        ).reason());
    }

    @Test
    void classifiesAssignedReadyOfflineDelayOnTrackAndUnknown() {
        UUID riderId = UUID.randomUUID();

        // Rider offline beats pickup delay
        assertEquals(DelayReason.RIDER_OFFLINE, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, riderId, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 1, 0, 0, true, NOW.minusSeconds(20 * 60)),
                        null, null, List.of())
        ).reason());

        // 15 min elapsed >= 10 min threshold
        assertEquals(DelayReason.RIDER_EN_ROUTE_TO_PICKUP_DELAY, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 1, 0, 0, true, NOW.minusSeconds(15 * 60)),
                        null, null, List.of())
        ).reason());

        // 4 min elapsed < 10 min threshold
        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 1, 0, 0, true, NOW.minusSeconds(4 * 60)),
                        null, null, List.of())
        ).reason());

        // Missing verified rider acceptance timestamp -> UNKNOWN
        assertEquals(DelayReason.UNKNOWN, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 1, 0, 0, true, null),
                        null, null, List.of())
        ).reason());
    }

    @Test
    void classifiesPickedUpOfflineDelayOnTrackAndMissingPickupTimestamp() {
        UUID riderId = UUID.randomUUID();

        assertEquals(DelayReason.RIDER_OFFLINE, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PICKED_UP, riderId, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, NOW.minusSeconds(40 * 60), List.of())
        ).reason());

        // 35 min elapsed >= 30 min threshold
        assertEquals(DelayReason.DELIVERY_IN_PROGRESS_DELAY, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PICKED_UP, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, NOW.minusSeconds(35 * 60), List.of())
        ).reason());

        // 12 min elapsed < 30 min threshold
        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PICKED_UP, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, NOW.minusSeconds(12 * 60), List.of())
        ).reason());

        // Missing verified pickedUpAt -> UNKNOWN (never assumes Order.updatedAt!)
        DelayClassification unknown = classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PICKED_UP, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, null, List.of())
        );
        assertEquals(DelayReason.UNKNOWN, unknown.reason());
        assertFalse(unknown.evidence().isEmpty());
    }

    @Test
    void enforcesExactThresholdBoundariesAndOverlappingPriorityRules() {
        UUID riderId = UUID.randomUUID();

        // Exact kitchen prep boundary: 19m ON_TRACK, 20m KITCHEN_PREP_DELAY
        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.ACCEPTED, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, NOW.minusSeconds(19 * 60)), null, null, null, List.of())
        ).reason());
        assertEquals(DelayReason.KITCHEN_PREP_DELAY, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.ACCEPTED, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, NOW.minusSeconds(20 * 60)), null, null, null, List.of())
        ).reason());

        // Exact pickup boundary: 9m ON_TRACK, 10m RIDER_EN_ROUTE_TO_PICKUP_DELAY
        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 1, 0, 0, true, NOW.minusSeconds(9 * 60)), null, null, List.of())
        ).reason());
        assertEquals(DelayReason.RIDER_EN_ROUTE_TO_PICKUP_DELAY, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null),
                        dispatch(0, 1, 0, 0, true, NOW.minusSeconds(10 * 60)), null, null, List.of())
        ).reason());

        // Exact delivery boundary: 29m ON_TRACK, 30m DELIVERY_IN_PROGRESS_DELAY
        assertEquals(DelayReason.ON_TRACK, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PICKED_UP, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, NOW.minusSeconds(29 * 60), List.of())
        ).reason());
        assertEquals(DelayReason.DELIVERY_IN_PROGRESS_DELAY, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.PICKED_UP, riderId, true, RESTAURANT),
                        payment(PaymentStatus.PAID, null), null, null, NOW.minusSeconds(30 * 60), List.of())
        ).reason());

        // Terminal states override offline/payment/missing-location conditions
        assertEquals(DelayReason.ORDER_CANCELLED, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.CANCELLED, riderId, false, null),
                        payment(PaymentStatus.PENDING, null), dispatch(1, 0, 1, 1, false, null), nearby(true, 0), null, List.of())
        ).reason());
        assertEquals(DelayReason.ORDER_DELIVERED, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.DELIVERED, riderId, false, null),
                        payment(PaymentStatus.PAID, null), null, null, NOW.minusSeconds(60 * 60), List.of())
        ).reason());

        // Rejected-only offer with nearby riders unchecked still classifies OFFER_EXPIRED_OR_REJECTED (not NO_NEARBY_RIDERS)
        assertEquals(DelayReason.OFFER_EXPIRED_OR_REJECTED, classifier.classify(
                new OrderDiagnostics(snapshot(OrderStatus.READY, null, false, RESTAURANT),
                        payment(PaymentStatus.PAID, null), dispatch(0, 0, 1, 0, true, null), nearby(false, null), null, List.of())
        ).reason());

        // Verify all 13 enum values remain defined and handled
        assertEquals(13, DelayReason.values().length);
    }
}
