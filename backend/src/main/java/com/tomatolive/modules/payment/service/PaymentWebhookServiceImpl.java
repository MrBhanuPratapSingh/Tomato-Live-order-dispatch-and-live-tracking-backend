package com.tomatolive.modules.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.payment.dto.PaymentWebhookPayload;
import com.tomatolive.modules.payment.dto.PaymentWebhookResponse;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.payment.exception.InvalidWebhookPayloadException;
import com.tomatolive.modules.payment.exception.PaymentAmountMismatchException;
import com.tomatolive.modules.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional, idempotent payment webhook processor.
 * Verifies the raw-body HMAC signature before parsing JSON, guards order transitions with
 * pessimistic row locking, and enforces webhook event uniqueness via PostgreSQL constraints.
 */
@Service
public class PaymentWebhookServiceImpl implements PaymentWebhookService {

    public static final String EVENT_PAYMENT_SUCCEEDED = "payment.succeeded";
    private static final int MAX_EVENT_ID_LENGTH = 128;
    private static final int MAX_EVENT_TYPE_LENGTH = 64;

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookServiceImpl.class);

    private final PaymentWebhookSignatureVerifier signatureVerifier;
    private final PaymentWebhookEventRepository webhookEventRepository;
    private final OrderRepository orderRepository;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readNewTx;
    private final Clock clock;

    @Autowired
    public PaymentWebhookServiceImpl(
            PaymentWebhookSignatureVerifier signatureVerifier,
            PaymentWebhookEventRepository webhookEventRepository,
            OrderRepository orderRepository,
            ApplicationEventPublisher applicationEventPublisher,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this(
                signatureVerifier,
                webhookEventRepository,
                orderRepository,
                applicationEventPublisher,
                objectMapper,
                transactionManager,
                Clock.systemUTC()
        );
    }

    public PaymentWebhookServiceImpl(
            PaymentWebhookSignatureVerifier signatureVerifier,
            PaymentWebhookEventRepository webhookEventRepository,
            OrderRepository orderRepository,
            ApplicationEventPublisher applicationEventPublisher,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.signatureVerifier = signatureVerifier;
        this.webhookEventRepository = webhookEventRepository;
        this.orderRepository = orderRepository;
        this.applicationEventPublisher = applicationEventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;

        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);

        this.readNewTx = new TransactionTemplate(transactionManager);
        this.readNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readNewTx.setReadOnly(true);
    }

    @Override
    public PaymentWebhookResponse processWebhook(String signatureHeader, byte[] rawBody) {
        // 1. Always verify HMAC signature against the exact raw wire bytes BEFORE parsing JSON.
        signatureVerifier.verify(signatureHeader, rawBody);

        // 2. Parse and validate the payload structure.
        PaymentWebhookPayload payload = parsePayload(rawBody);
        String eventId = normalizeRequired(payload.id(), "id", MAX_EVENT_ID_LENGTH);
        String eventType = normalizeRequired(payload.type(), "type", MAX_EVENT_TYPE_LENGTH);

        if (!EVENT_PAYMENT_SUCCEEDED.equals(eventType)) {
            return recordUnsupportedEvent(eventId, eventType, payload.data());
        }

        PaymentWebhookPayload.PaymentData data = payload.data();
        if (data == null) {
            throw new InvalidWebhookPayloadException("Webhook payload 'data' is required for payment.succeeded.");
        }
        UUID orderId = parseOrderId(data.orderId());
        BigDecimal amount = validateAmount(data.amount());

        try {
            return writeTx.execute(status -> processPaymentSucceededInTx(eventId, eventType, orderId, amount));
        } catch (DataIntegrityViolationException ex) {
            // Re-read in a fresh transaction because PostgreSQL aborts the losing transaction on unique conflict.
            return readNewTx.execute(status ->
                    webhookEventRepository.findByEventId(eventId)
                            .map(existing -> duplicateResponse(eventId, eventType, existing.getOrderId()))
                            .orElseThrow(() -> ex)
            );
        }
    }

    private PaymentWebhookResponse processPaymentSucceededInTx(
            String eventId,
            String eventType,
            UUID orderId,
            BigDecimal amount
    ) {
        Optional<PaymentWebhookEvent> existingOpt = webhookEventRepository.findByEventId(eventId);
        if (existingOpt.isPresent()) {
            log.info("Duplicate payment webhook ignored: eventId={}", eventId);
            return duplicateResponse(eventId, eventType, existingOpt.get().getOrderId());
        }

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (order.getTotalAmount() == null || amount.compareTo(order.getTotalAmount()) != 0) {
            throw new PaymentAmountMismatchException(orderId, order.getTotalAmount(), amount);
        }

        Instant nowInstant = clock.instant();
        LocalDateTime now = LocalDateTime.ofInstant(nowInstant, ZoneOffset.UTC);

        if (order.getStatus() == OrderStatus.CANCELLED) {
            PaymentWebhookEvent ignored = new PaymentWebhookEvent(
                    eventId,
                    eventType,
                    orderId,
                    amount,
                    WebhookProcessingStatus.IGNORED,
                    now,
                    now
            );
            webhookEventRepository.saveAndFlush(ignored);
            log.info("Payment webhook ignored for CANCELLED orderId={} eventId={}", orderId, eventId);
            return new PaymentWebhookResponse(
                    eventId,
                    eventType,
                    orderId,
                    WebhookProcessingStatus.IGNORED.name(),
                    "Order is cancelled; payment webhook recorded without reopening the order."
            );
        }

        if (order.getStatus() != OrderStatus.PLACED) {
            // Never move an order backwards or emit duplicate ACCEPTED transitions.
            PaymentWebhookEvent ignored = new PaymentWebhookEvent(
                    eventId,
                    eventType,
                    orderId,
                    amount,
                    WebhookProcessingStatus.IGNORED,
                    now,
                    now
            );
            webhookEventRepository.saveAndFlush(ignored);
            log.info("Payment webhook ignored for already-advanced orderId={} status={} eventId={}",
                    orderId, order.getStatus(), eventId);
            return new PaymentWebhookResponse(
                    eventId,
                    eventType,
                    orderId,
                    WebhookProcessingStatus.IGNORED.name(),
                    "Order is already beyond PLACED status; webhook recorded without changing order status."
            );
        }

        order.setPaymentStatus(PaymentStatus.PAID);
        order.setStatus(OrderStatus.ACCEPTED);
        Order updatedOrder = orderRepository.saveAndFlush(order);

        PaymentWebhookEvent processed = new PaymentWebhookEvent(
                eventId,
                eventType,
                orderId,
                amount,
                WebhookProcessingStatus.PROCESSED,
                now,
                now
        );
        webhookEventRepository.saveAndFlush(processed);

        // Publish inside the transaction so M5 @TransactionalEventListener(AFTER_COMMIT)
        // emits the live SSE update only after PostgreSQL commits.
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                updatedOrder.getId(),
                OrderStatus.ACCEPTED,
                nowInstant
        ));

        log.info("Processed payment.succeeded webhook eventId={} orderId={}", eventId, orderId);
        return new PaymentWebhookResponse(
                eventId,
                eventType,
                orderId,
                WebhookProcessingStatus.PROCESSED.name(),
                "Payment verified and order accepted."
        );
    }

    private PaymentWebhookResponse recordUnsupportedEvent(
            String eventId,
            String eventType,
            PaymentWebhookPayload.PaymentData data
    ) {
        UUID optionalOrderId = tryParseOptionalOrderId(data != null ? data.orderId() : null);
        BigDecimal optionalAmount = (data != null && data.amount() != null && data.amount().signum() >= 0)
                ? data.amount()
                : null;
        try {
            return writeTx.execute(status -> {
                Optional<PaymentWebhookEvent> existingOpt = webhookEventRepository.findByEventId(eventId);
                if (existingOpt.isPresent()) {
                    return duplicateResponse(eventId, eventType, existingOpt.get().getOrderId());
                }
                LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
                PaymentWebhookEvent ignored = new PaymentWebhookEvent(
                        eventId,
                        eventType,
                        optionalOrderId,
                        optionalAmount,
                        WebhookProcessingStatus.IGNORED,
                        now,
                        now
                );
                webhookEventRepository.saveAndFlush(ignored);
                log.info("Recorded unsupported webhook eventId={} type={} as IGNORED", eventId, eventType);
                return new PaymentWebhookResponse(
                        eventId,
                        eventType,
                        optionalOrderId,
                        WebhookProcessingStatus.IGNORED.name(),
                        "Unsupported webhook event type recorded and ignored."
                );
            });
        } catch (DataIntegrityViolationException ex) {
            return readNewTx.execute(status ->
                    webhookEventRepository.findByEventId(eventId)
                            .map(existing -> duplicateResponse(eventId, eventType, existing.getOrderId()))
                            .orElseThrow(() -> ex)
            );
        }
    }

    private PaymentWebhookPayload parsePayload(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            throw new InvalidWebhookPayloadException("Webhook request body must not be empty.");
        }
        try {
            PaymentWebhookPayload payload = objectMapper.readValue(rawBody, PaymentWebhookPayload.class);
            if (payload == null) {
                throw new InvalidWebhookPayloadException("Webhook payload must not be null.");
            }
            return payload;
        } catch (IOException ex) {
            throw new InvalidWebhookPayloadException("Malformed JSON payment webhook payload.", ex);
        }
    }

    private String normalizeRequired(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new InvalidWebhookPayloadException("Webhook field '" + fieldName + "' is required.");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new InvalidWebhookPayloadException(
                    "Webhook field '" + fieldName + "' must not exceed " + maxLength + " characters."
            );
        }
        return trimmed;
    }

    private UUID parseOrderId(String rawOrderId) {
        if (rawOrderId == null || rawOrderId.isBlank()) {
            throw new InvalidWebhookPayloadException("Webhook field 'data.order_id' is required.");
        }
        try {
            return UUID.fromString(rawOrderId.trim());
        } catch (IllegalArgumentException ex) {
            throw new InvalidWebhookPayloadException("Webhook field 'data.order_id' must be a valid UUID.", ex);
        }
    }

    private UUID tryParseOptionalOrderId(String rawOrderId) {
        if (rawOrderId == null || rawOrderId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(rawOrderId.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private BigDecimal validateAmount(BigDecimal amount) {
        if (amount == null) {
            throw new InvalidWebhookPayloadException("Webhook field 'data.amount' is required.");
        }
        if (amount.signum() < 0) {
            throw new InvalidWebhookPayloadException("Webhook field 'data.amount' must be non-negative.");
        }
        return amount;
    }

    private PaymentWebhookResponse duplicateResponse(String eventId, String eventType, UUID orderId) {
        return new PaymentWebhookResponse(
                eventId,
                eventType,
                orderId,
                "DUPLICATE",
                "Duplicate webhook event ignored."
        );
    }
}
