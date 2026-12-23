package com.tomatolive.modules.support.service;

import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.SupportAskRequest;
import com.tomatolive.modules.support.dto.SupportAskResponse;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.security.CustomUserDetails;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Orchestrates read-only AI-assisted customer support strictly from verified order data.
 * Intentionally holds no outer database transaction so optional external LLM HTTP calls
 * never tie up PostgreSQL connections.
 */
@Service
public class SupportServiceImpl implements SupportService {

    private static final String ROLE_CUSTOMER = "ROLE_CUSTOMER";
    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    private final OrderRepository orderRepository;
    private final SupportToolService supportToolService;
    private final DelayReasonClassifier delayReasonClassifier;
    private final SupportAnswerGenerator answerGenerator;
    private final Clock clock;

    @Autowired
    public SupportServiceImpl(
            OrderRepository orderRepository,
            SupportToolService supportToolService,
            DelayReasonClassifier delayReasonClassifier,
            SupportAnswerGenerator answerGenerator
    ) {
        this(orderRepository, supportToolService, delayReasonClassifier, answerGenerator, Clock.systemUTC());
    }

    public SupportServiceImpl(
            OrderRepository orderRepository,
            SupportToolService supportToolService,
            DelayReasonClassifier delayReasonClassifier,
            SupportAnswerGenerator answerGenerator,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.supportToolService = supportToolService;
        this.delayReasonClassifier = delayReasonClassifier;
        this.answerGenerator = answerGenerator;
        this.clock = clock;
    }

    @Override
    public SupportAskResponse ask(CustomUserDetails actor, SupportAskRequest request) {
        if (actor == null || actor.getUserId() == null) {
            throw new AccessDeniedException("Authenticated principal is required.");
        }
        boolean isAdmin = hasRole(actor, ROLE_ADMIN);
        boolean isCustomer = hasRole(actor, ROLE_CUSTOMER);
        if (!isAdmin && !isCustomer) {
            throw new AccessDeniedException("Only customers or admins can use customer support.");
        }
        if (request == null || request.getQuestion() == null || request.getQuestion().isBlank()) {
            throw new IllegalArgumentException("Question is required.");
        }

        UUID targetOrderId = resolveTargetOrderId(actor, isAdmin, request.getOrderId());

        // Tool service enforces owning-CUSTOMER / ADMIN authorization before reading any order facts.
        OrderDiagnostics diagnostics = supportToolService.collectOrderDiagnostics(actor, targetOrderId);
        DelayClassification classification = delayReasonClassifier.classify(diagnostics);
        GeneratedAnswer generated = answerGenerator.generateAnswer(
                request.getQuestion().trim(),
                diagnostics,
                classification
        );

        OrderTrackingSnapshot snapshot = diagnostics.trackingSnapshot();
        EtaInfoDto eta = snapshot.eta();
        PaymentStatus paymentStatus = diagnostics.payment() != null ? diagnostics.payment().paymentStatus() : null;

        return new SupportAskResponse(
                snapshot.orderId(),
                generated.answer(),
                snapshot.status(),
                paymentStatus,
                eta != null ? eta.etaMinutes() : null,
                eta != null ? eta.etaPhase() : null,
                snapshot.riderOnline(),
                classification,
                diagnostics.toolsUsed(),
                generated.answerSource(),
                clock.instant()
        );
    }

    private UUID resolveTargetOrderId(CustomUserDetails actor, boolean isAdmin, UUID requestedOrderId) {
        if (requestedOrderId != null) {
            return requestedOrderId;
        }
        if (isAdmin) {
            throw new IllegalArgumentException("Order ID is required for admin support requests.");
        }
        List<Order> customerOrders = orderRepository.findByCustomerIdOrderByCreatedAtDesc(actor.getUserId());
        if (customerOrders.isEmpty()) {
            throw new OrderNotFoundException("No orders were found for your account.");
        }
        return customerOrders.get(0).getId();
    }

    private boolean hasRole(CustomUserDetails user, String roleAuthority) {
        return user.getAuthorities().stream()
                .anyMatch(authority -> roleAuthority.equals(authority.getAuthority()));
    }
}
