package com.tomatolive.modules.support.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.support.enums.DelayReason;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeterministicSupportAnswerGeneratorTest {

    private static final Instant NOW = Instant.parse("2026-12-23T20:00:00Z");
    private final DeterministicSupportAnswerGenerator generator = new DeterministicSupportAnswerGenerator();

    private OrderDiagnostics diagnostics(
            OrderStatus status,
            PaymentStatus paymentStatus,
            UUID riderId,
            boolean riderOnline,
            Integer etaMinutes,
            EtaPhase etaPhase,
            DispatchDiagnostics dispatch
    ) {
        OrderTrackingSnapshot snapshot = new OrderTrackingSnapshot(
                UUID.randomUUID(), status, riderId, riderOnline, null,
                new LocationPointDto(28.6139, 77.2090),
                new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(etaMinutes, etaMinutes != null ? 1.8 : null, etaPhase,
                        etaMinutes != null ? "HAVERSINE_ESTIMATE" : null),
                NOW, NOW, 0L
        );
        PaymentDiagnostics payment = new PaymentDiagnostics(
                paymentStatus,
                paymentStatus == PaymentStatus.PAID ? 1 : 0,
                paymentStatus == PaymentStatus.PAID ? "payment.succeeded" : null,
                paymentStatus == PaymentStatus.PAID ? WebhookProcessingStatus.PROCESSED : null,
                paymentStatus == PaymentStatus.PAID ? NOW.minusSeconds(600) : null,
                paymentStatus == PaymentStatus.PAID ? NOW.minusSeconds(600) : null,
                List.of()
        );
        return new OrderDiagnostics(snapshot, payment, dispatch,
                new NearbyRiderAvailability(false, null, 5.0, 20, List.of()), null, List.of());
    }

    @Test
    void answersWhereIsMyOrderWithLiveEtaAndWithoutInventingUnavailableEta() {
        OrderDiagnostics live = diagnostics(OrderStatus.PICKED_UP, PaymentStatus.PAID,
                UUID.randomUUID(), true, 7, EtaPhase.TO_DESTINATION, null);
        GeneratedAnswer liveAnswer = generator.generateAnswer("Where is my order?", live,
                new DelayClassification(DelayReason.ON_TRACK, "NONE", "On track.", List.of()));
        assertEquals(GeneratedAnswer.SOURCE_DETERMINISTIC, liveAnswer.answerSource());
        assertTrue(liveAnswer.answer().contains("PICKED_UP"));
        assertTrue(liveAnswer.answer().contains("7 minutes"));
        assertTrue(liveAnswer.answer().contains("online"));

        OrderDiagnostics offline = diagnostics(OrderStatus.PICKED_UP, PaymentStatus.PAID,
                UUID.randomUUID(), false, null, EtaPhase.RIDER_OFFLINE, null);
        GeneratedAnswer offlineAnswer = generator.generateAnswer("Where is my order?", offline,
                new DelayClassification(DelayReason.RIDER_OFFLINE, "HIGH", "Rider signal expired.", List.of()));
        assertTrue(offlineAnswer.answer().contains("offline"));
        assertTrue(offlineAnswer.answer().contains("ETA is currently unavailable"));
        assertFalse(offlineAnswer.answer().contains("minutes"));
    }

    @Test
    void answersWhyIsMyOrderLateWithClassificationAndOfferCounts() {
        DispatchDiagnostics dispatch = new DispatchDiagnostics(2, 0, 0, 1, 1, true, null, null, List.of());
        OrderDiagnostics diag = diagnostics(OrderStatus.READY, PaymentStatus.PAID,
                null, false, null, EtaPhase.AWAITING_RIDER, dispatch);
        DelayClassification classification = new DelayClassification(
                DelayReason.OFFER_EXPIRED_OR_REJECTED, "MEDIUM",
                "Previous rider offers expired or were rejected.", List.of()
        );

        GeneratedAnswer answer = generator.generateAnswer("Why is my order late?", diag, classification);
        assertTrue(answer.answer().contains("OFFER_EXPIRED_OR_REJECTED"));
        assertTrue(answer.answer().contains("1 expired"));
        assertTrue(answer.answer().contains("1 rejected"));
        assertTrue(answer.answer().contains("ETA is currently unavailable"));
    }

    @Test
    void answersPaymentStatusQuestionAccurately() {
        OrderDiagnostics unpaid = diagnostics(OrderStatus.PLACED, PaymentStatus.PENDING,
                null, false, null, EtaPhase.PREPARING, null);
        GeneratedAnswer unpaidAnswer = generator.generateAnswer("What is my payment status?", unpaid,
                new DelayClassification(DelayReason.PAYMENT_PENDING, "MEDIUM", "Awaiting payment.", List.of()));
        assertTrue(unpaidAnswer.answer().contains("PENDING"));
        assertTrue(unpaidAnswer.answer().contains("PLACED"));

        OrderDiagnostics paid = diagnostics(OrderStatus.ACCEPTED, PaymentStatus.PAID,
                null, false, null, EtaPhase.PREPARING, null);
        GeneratedAnswer paidAnswer = generator.generateAnswer("Did I pay successfully?", paid,
                new DelayClassification(DelayReason.ON_TRACK, "NONE", "Preparing.", List.of()));
        assertTrue(paidAnswer.answer().contains("PAID"));
        assertTrue(paidAnswer.answer().contains("PROCESSED"));
    }

    @Test
    void answersRiderAssignmentQuestionForAssignedAndUnassignedCases() {
        OrderDiagnostics unassignedMissingLoc = diagnostics(OrderStatus.READY, PaymentStatus.PAID,
                null, false, null, EtaPhase.AWAITING_RIDER,
                new DispatchDiagnostics(0, 0, 0, 0, 0, false, null, null, List.of()));
        GeneratedAnswer missingLocAnswer = generator.generateAnswer("Has a rider been assigned?", unassignedMissingLoc,
                new DelayClassification(DelayReason.MISSING_RESTAURANT_LOCATION, "HIGH", "Missing location.", List.of()));
        assertTrue(missingLocAnswer.answer().contains("No rider is currently assigned"));
        assertTrue(missingLocAnswer.answer().contains("pickup location is not configured"));

        OrderDiagnostics assignedOnline = diagnostics(OrderStatus.READY, PaymentStatus.PAID,
                UUID.randomUUID(), true, 12, EtaPhase.TO_PICKUP, null);
        GeneratedAnswer assignedAnswer = generator.generateAnswer("Has a rider been assigned?", assignedOnline,
                new DelayClassification(DelayReason.ON_TRACK, "NONE", "On track.", List.of()));
        assertTrue(assignedAnswer.answer().contains("Yes, a rider has been assigned"));
        assertTrue(assignedAnswer.answer().contains("12 minutes"));
    }

    @Test
    void handlesDeliveredCancelledAndMissingDiagnosticsCleanly() {
        OrderDiagnostics delivered = diagnostics(OrderStatus.DELIVERED, PaymentStatus.PAID,
                UUID.randomUUID(), false, 0, EtaPhase.COMPLETED, null);
        assertTrue(generator.generateAnswer("Where is my order?", delivered,
                new DelayClassification(DelayReason.ORDER_DELIVERED, "INFO", "Delivered.", List.of()))
                .answer().contains("delivered"));

        OrderDiagnostics cancelled = diagnostics(OrderStatus.CANCELLED, PaymentStatus.PENDING,
                null, false, null, EtaPhase.CANCELLED, null);
        assertTrue(generator.generateAnswer("Where is my order?", cancelled,
                new DelayClassification(DelayReason.ORDER_CANCELLED, "INFO", "Cancelled.", List.of()))
                .answer().contains("cancelled"));

        assertTrue(generator.generateAnswer("Where?", null, null).answer().contains("could not verify"));
    }
}
