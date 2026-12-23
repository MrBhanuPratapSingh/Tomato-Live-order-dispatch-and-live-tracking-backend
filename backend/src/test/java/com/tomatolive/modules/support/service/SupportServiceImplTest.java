package com.tomatolive.modules.support.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.support.dto.SupportAskRequest;
import com.tomatolive.modules.support.dto.SupportAskResponse;
import com.tomatolive.modules.support.enums.DelayReason;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.security.CustomUserDetails;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(MockitoExtension.class)
class SupportServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-23T20:00:00Z");

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private SupportToolService supportToolService;

    @Mock
    private DelayReasonClassifier delayReasonClassifier;

    @Mock
    private SupportAnswerGenerator answerGenerator;

    private SupportServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SupportServiceImpl(
                orderRepository,
                supportToolService,
                delayReasonClassifier,
                answerGenerator,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private CustomUserDetails principal(UUID userId, String role) {
        return new CustomUserDetails(userId, role.toLowerCase() + "@example.com", "bcrypt-hash",
                List.of(new SimpleGrantedAuthority(role)));
    }

    private OrderDiagnostics sampleDiagnostics(UUID orderId) {
        OrderTrackingSnapshot snapshot = new OrderTrackingSnapshot(
                orderId, OrderStatus.PICKED_UP, UUID.randomUUID(), true, null,
                new LocationPointDto(28.6139, 77.2090), new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(6, 1.5, EtaPhase.TO_DESTINATION, "HAVERSINE_ESTIMATE"), NOW, NOW, 0L
        );
        PaymentDiagnostics payment = new PaymentDiagnostics(PaymentStatus.PAID, 1, "payment.succeeded", null, NOW, NOW, List.of());
        DispatchDiagnostics dispatch = new DispatchDiagnostics(1, 0, 1, 0, 0, true, NOW, null, List.of());
        return new OrderDiagnostics(snapshot, payment, dispatch,
                new NearbyRiderAvailability(false, null, 5.0, 20, List.of()), null,
                List.of(SupportToolService.TOOL_TRACKING_SNAPSHOT, SupportToolService.TOOL_PAYMENT_STATUS));
    }

    @Test
    void customerWithOmittedOrderIdUsesLatestOrderAndReturnsGroundedResponse() {
        UUID customerId = UUID.randomUUID();
        UUID latestOrderId = UUID.randomUUID();
        CustomUserDetails customer = principal(customerId, "ROLE_CUSTOMER");

        Order latestOrder = new Order(customerId, UUID.randomUUID(), OrderStatus.PICKED_UP,
                new BigDecimal("299.00"), "221B Baker St", 28.6319, 77.2090);
        latestOrder.setId(latestOrderId);

        OrderDiagnostics diagnostics = sampleDiagnostics(latestOrderId);
        DelayClassification classification = new DelayClassification(DelayReason.ON_TRACK, "NONE", "On track.", List.of());

        when(orderRepository.findByCustomerIdOrderByCreatedAtDesc(customerId)).thenReturn(List.of(latestOrder));
        when(supportToolService.collectOrderDiagnostics(customer, latestOrderId)).thenReturn(diagnostics);
        when(delayReasonClassifier.classify(diagnostics)).thenReturn(classification);
        when(answerGenerator.generateAnswer("Where is my order?", diagnostics, classification))
                .thenReturn(new GeneratedAnswer("Your order is 6 minutes away.", GeneratedAnswer.SOURCE_DETERMINISTIC));

        SupportAskResponse response = service.ask(customer, new SupportAskRequest(null, "  Where is my order?  "));

        assertEquals(latestOrderId, response.orderId());
        assertEquals("Your order is 6 minutes away.", response.answer());
        assertEquals(OrderStatus.PICKED_UP, response.orderStatus());
        assertEquals(PaymentStatus.PAID, response.paymentStatus());
        assertEquals(6, response.etaMinutes());
        assertEquals(EtaPhase.TO_DESTINATION, response.etaPhase());
        assertEquals(GeneratedAnswer.SOURCE_DETERMINISTIC, response.answerSource());
        assertEquals(diagnostics.toolsUsed(), response.toolsUsed());
        assertEquals(NOW, response.answeredAt());
    }

    @Test
    void customerWithNoOrdersThrowsOrderNotFound() {
        UUID customerId = UUID.randomUUID();
        CustomUserDetails customer = principal(customerId, "ROLE_CUSTOMER");
        when(orderRepository.findByCustomerIdOrderByCreatedAtDesc(customerId)).thenReturn(List.of());

        assertThrows(OrderNotFoundException.class,
                () -> service.ask(customer, new SupportAskRequest(null, "Where is my order?")));
        verifyNoInteractions(supportToolService, delayReasonClassifier, answerGenerator);
    }

    @Test
    void adminMustSupplyOrderIdExplicitlyAndCanQuerySpecifiedOrder() {
        CustomUserDetails admin = principal(UUID.randomUUID(), "ROLE_ADMIN");

        assertThrows(IllegalArgumentException.class,
                () -> service.ask(admin, new SupportAskRequest(null, "Where is this order?")));
        verifyNoInteractions(orderRepository, supportToolService, delayReasonClassifier, answerGenerator);

        UUID orderId = UUID.randomUUID();
        OrderDiagnostics diagnostics = sampleDiagnostics(orderId);
        DelayClassification classification = new DelayClassification(DelayReason.ON_TRACK, "NONE", "On track.", List.of());
        when(supportToolService.collectOrderDiagnostics(admin, orderId)).thenReturn(diagnostics);
        when(delayReasonClassifier.classify(diagnostics)).thenReturn(classification);
        when(answerGenerator.generateAnswer(any(), any(), any()))
                .thenReturn(new GeneratedAnswer("LLM summary", GeneratedAnswer.SOURCE_LLM));

        SupportAskResponse response = service.ask(admin, new SupportAskRequest(orderId, "Status?"));
        assertEquals(orderId, response.orderId());
        assertEquals(GeneratedAnswer.SOURCE_LLM, response.answerSource());
    }

    @Test
    void customerCannotAccessAnotherCustomersOrderAndNonSupportRolesAreDenied() {
        UUID orderId = UUID.randomUUID();
        CustomUserDetails otherCustomer = principal(UUID.randomUUID(), "ROLE_CUSTOMER");
        when(supportToolService.collectOrderDiagnostics(otherCustomer, orderId))
                .thenThrow(new AccessDeniedException("Forbidden"));

        assertThrows(AccessDeniedException.class,
                () -> service.ask(otherCustomer, new SupportAskRequest(orderId, "Where is it?")));
        verifyNoInteractions(delayReasonClassifier, answerGenerator);

        CustomUserDetails restaurant = principal(UUID.randomUUID(), "ROLE_RESTAURANT");
        CustomUserDetails rider = principal(UUID.randomUUID(), "ROLE_RIDER");
        assertThrows(AccessDeniedException.class,
                () -> service.ask(restaurant, new SupportAskRequest(orderId, "Status?")));
        assertThrows(AccessDeniedException.class,
                () -> service.ask(rider, new SupportAskRequest(orderId, "Status?")));
        verify(orderRepository, org.mockito.Mockito.never()).findByCustomerIdOrderByCreatedAtDesc(any());
    }
}
