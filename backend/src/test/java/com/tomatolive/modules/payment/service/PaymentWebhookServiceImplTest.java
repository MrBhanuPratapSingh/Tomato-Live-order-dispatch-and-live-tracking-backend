package com.tomatolive.modules.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.exception.OrderNotFoundException;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.payment.config.PaymentProperties;
import com.tomatolive.modules.payment.dto.PaymentWebhookResponse;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.payment.enums.WebhookProcessingStatus;
import com.tomatolive.modules.payment.exception.InvalidWebhookPayloadException;
import com.tomatolive.modules.payment.exception.InvalidWebhookSignatureException;
import com.tomatolive.modules.payment.exception.PaymentAmountMismatchException;
import com.tomatolive.modules.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.modules.tracking.event.OrderStatusChangedEvent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class PaymentWebhookServiceImplTest {

    private static final String TEST_SECRET = "unit-test-webhook-secret";
    private static final Instant NOW = Instant.parse("2026-12-23T19:00:00Z");

    @Mock
    private PaymentWebhookEventRepository webhookEventRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    private PaymentWebhookServiceImpl service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        PaymentWebhookSignatureVerifier verifier = new PaymentWebhookSignatureVerifier(
                new PaymentProperties(TEST_SECRET, 300),
                clock
        );
        service = new PaymentWebhookServiceImpl(
                verifier,
                webhookEventRepository,
                orderRepository,
                applicationEventPublisher,
                new ObjectMapper(),
                new NoOpTransactionManager(),
                clock
        );
    }

    private byte[] jsonBytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private String validHeader(byte[] rawBody) {
        return PaymentWebhookSignatureVerifierTest.sign(TEST_SECRET, NOW.getEpochSecond(), rawBody);
    }

    private Order sampleOrder(UUID orderId, BigDecimal amount, OrderStatus status, PaymentStatus paymentStatus) {
        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), status, amount,
                "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(paymentStatus);
        return order;
    }

    @Test
    void processesValidPaymentSucceededAndUsesCompareToForAmount() {
        UUID orderId = UUID.randomUUID();
        byte[] body = jsonBytes("{\"id\":\"evt_100\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":299}}");
        Order order = sampleOrder(orderId, new BigDecimal("299.00"), OrderStatus.PLACED, PaymentStatus.PENDING);

        when(webhookEventRepository.findByEventId("evt_100")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentWebhookResponse response = service.processWebhook(validHeader(body), body);

        assertEquals("PROCESSED", response.status());
        assertEquals(orderId, response.orderId());
        assertEquals(PaymentStatus.PAID, order.getPaymentStatus());
        assertEquals(OrderStatus.ACCEPTED, order.getStatus());

        ArgumentCaptor<PaymentWebhookEvent> savedEventCaptor = ArgumentCaptor.forClass(PaymentWebhookEvent.class);
        verify(webhookEventRepository).saveAndFlush(savedEventCaptor.capture());
        assertEquals("evt_100", savedEventCaptor.getValue().getEventId());
        assertEquals(WebhookProcessingStatus.PROCESSED, savedEventCaptor.getValue().getProcessingStatus());

        ArgumentCaptor<OrderStatusChangedEvent> statusEventCaptor = ArgumentCaptor.forClass(OrderStatusChangedEvent.class);
        verify(applicationEventPublisher).publishEvent(statusEventCaptor.capture());
        assertEquals(orderId, statusEventCaptor.getValue().orderId());
        assertEquals(OrderStatus.ACCEPTED, statusEventCaptor.getValue().status());
        assertEquals(NOW, statusEventCaptor.getValue().updatedAt());
    }

    @Test
    void rejectsAmountMismatchWithoutUpdatingOrderOrRecordingProcessedEvent() {
        UUID orderId = UUID.randomUUID();
        byte[] body = jsonBytes("{\"id\":\"evt_mismatch\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":298.99}}");
        Order order = sampleOrder(orderId, new BigDecimal("299.00"), OrderStatus.PLACED, PaymentStatus.PENDING);

        when(webhookEventRepository.findByEventId("evt_mismatch")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        assertThrows(PaymentAmountMismatchException.class, () -> service.processWebhook(validHeader(body), body));
        assertEquals(PaymentStatus.PENDING, order.getPaymentStatus());
        assertEquals(OrderStatus.PLACED, order.getStatus());
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
        verify(webhookEventRepository, never()).saveAndFlush(any(PaymentWebhookEvent.class));
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void throwsNotFoundForUnknownOrder() {
        UUID orderId = UUID.randomUUID();
        byte[] body = jsonBytes("{\"id\":\"evt_missing\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":299}}");
        when(webhookEventRepository.findByEventId("evt_missing")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class, () -> service.processWebhook(validHeader(body), body));
        verify(webhookEventRepository, never()).saveAndFlush(any(PaymentWebhookEvent.class));
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void duplicateSequentialEventReturnsDuplicateWithoutReprocessing() {
        UUID orderId = UUID.randomUUID();
        byte[] body = jsonBytes("{\"id\":\"evt_dup\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":299}}");
        PaymentWebhookEvent existing = new PaymentWebhookEvent(
                "evt_dup", "payment.succeeded", orderId, new BigDecimal("299.00"),
                WebhookProcessingStatus.PROCESSED, LocalDateTime.now(), LocalDateTime.now()
        );
        when(webhookEventRepository.findByEventId("evt_dup")).thenReturn(Optional.of(existing));

        PaymentWebhookResponse response = service.processWebhook(validHeader(body), body);

        assertEquals("DUPLICATE", response.status());
        assertEquals(orderId, response.orderId());
        verifyNoInteractions(orderRepository, applicationEventPublisher);
    }

    @Test
    void concurrentDuplicateEventsProcessExactlyOnce() throws Exception {
        UUID orderId = UUID.randomUUID();
        byte[] body = jsonBytes("{\"id\":\"evt_race\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":299}}");
        String header = validHeader(body);
        Order order = sampleOrder(orderId, new BigDecimal("299.00"), OrderStatus.PLACED, PaymentStatus.PENDING);

        // Simulate PostgreSQL SELECT ... FOR UPDATE row locking held until transaction commit/rollback.
        ReentrantLock orderRowLock = new ReentrantLock();
        ThreadLocal<Boolean> holdsRowLock = ThreadLocal.withInitial(() -> false);
        PlatformTransactionManager rowLockingTxManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
                if (Boolean.TRUE.equals(holdsRowLock.get())) {
                    holdsRowLock.set(false);
                    orderRowLock.unlock();
                }
            }

            @Override
            public void rollback(TransactionStatus status) {
                if (Boolean.TRUE.equals(holdsRowLock.get())) {
                    holdsRowLock.set(false);
                    orderRowLock.unlock();
                }
            }
        };

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        PaymentWebhookSignatureVerifier verifier = new PaymentWebhookSignatureVerifier(
                new PaymentProperties(TEST_SECRET, 300),
                clock
        );
        PaymentWebhookServiceImpl concurrentService = new PaymentWebhookServiceImpl(
                verifier,
                webhookEventRepository,
                orderRepository,
                applicationEventPublisher,
                new ObjectMapper(),
                rowLockingTxManager,
                clock
        );

        Map<String, PaymentWebhookEvent> eventStore = new ConcurrentHashMap<>();
        AtomicInteger processedCount = new AtomicInteger();
        AtomicBoolean bothPassedInitialCheck = new AtomicBoolean(false);
        CountDownLatch initialCheckBarrier = new CountDownLatch(2);

        when(webhookEventRepository.findByEventId("evt_race")).thenAnswer(inv -> {
            Optional<PaymentWebhookEvent> found = Optional.ofNullable(eventStore.get("evt_race"));
            // Force both threads through the pre-lock check concurrently so the test always exercises the race.
            if (found.isEmpty() && !bothPassedInitialCheck.get()) {
                initialCheckBarrier.countDown();
                initialCheckBarrier.await(5, TimeUnit.SECONDS);
                bothPassedInitialCheck.set(true);
            }
            return found;
        });
        when(orderRepository.findByIdForUpdate(orderId)).thenAnswer(inv -> {
            orderRowLock.lock();
            holdsRowLock.set(true);
            return Optional.of(order);
        });
        when(orderRepository.saveAndFlush(order)).thenReturn(order);
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> {
            PaymentWebhookEvent candidate = inv.getArgument(0);
            if (eventStore.putIfAbsent(candidate.getEventId(), candidate) != null) {
                throw new DataIntegrityViolationException("uk_payment_webhook_events_event_id");
            }
            if (candidate.getProcessingStatus() == WebhookProcessingStatus.PROCESSED) {
                processedCount.incrementAndGet();
            }
            return candidate;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<PaymentWebhookResponse> f1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return concurrentService.processWebhook(header, body);
            });
            Future<PaymentWebhookResponse> f2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return concurrentService.processWebhook(header, body);
            });
            ready.await();
            start.countDown();

            String s1 = f1.get(5, TimeUnit.SECONDS).status();
            String s2 = f2.get(5, TimeUnit.SECONDS).status();
            assertEquals(1, processedCount.get());
            assertEquals(1, (s1.equals("PROCESSED") ? 1 : 0) + (s2.equals("PROCESSED") ? 1 : 0));
            assertEquals(1, (s1.equals("DUPLICATE") ? 1 : 0) + (s2.equals("DUPLICATE") ? 1 : 0));
            assertEquals(PaymentStatus.PAID, order.getPaymentStatus());
            assertEquals(OrderStatus.ACCEPTED, order.getStatus());
            assertEquals(WebhookProcessingStatus.PROCESSED, eventStore.get("evt_race").getProcessingStatus());
            verify(orderRepository, org.mockito.Mockito.times(1)).saveAndFlush(order);
            verify(applicationEventPublisher, org.mockito.Mockito.times(1))
                    .publishEvent(any(OrderStatusChangedEvent.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void doesNotResurrectCancelledOrderOrMoveAdvancedOrderBackwards() {
        UUID cancelledId = UUID.randomUUID();
        Order cancelled = sampleOrder(cancelledId, new BigDecimal("299.00"), OrderStatus.CANCELLED, PaymentStatus.PENDING);
        byte[] cancelledBody = jsonBytes("{\"id\":\"evt_cancel\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + cancelledId + "\",\"amount\":299}}");
        when(webhookEventRepository.findByEventId("evt_cancel")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(cancelledId)).thenReturn(Optional.of(cancelled));
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentWebhookResponse cancelledResp = service.processWebhook(validHeader(cancelledBody), cancelledBody);
        assertEquals("IGNORED", cancelledResp.status());
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals(PaymentStatus.PENDING, cancelled.getPaymentStatus());

        UUID readyId = UUID.randomUUID();
        Order ready = sampleOrder(readyId, new BigDecimal("299.00"), OrderStatus.READY, PaymentStatus.PAID);
        byte[] readyBody = jsonBytes("{\"id\":\"evt_ready\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + readyId + "\",\"amount\":299}}");
        when(webhookEventRepository.findByEventId("evt_ready")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(readyId)).thenReturn(Optional.of(ready));

        PaymentWebhookResponse readyResp = service.processWebhook(validHeader(readyBody), readyBody);
        assertEquals("IGNORED", readyResp.status());
        assertEquals(OrderStatus.READY, ready.getStatus());
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void unsupportedEventTypeIsRecordedAsIgnoredWithoutAcceptingOrder() {
        UUID orderId = UUID.randomUUID();
        byte[] body = jsonBytes("{\"id\":\"evt_fail\",\"type\":\"payment.failed\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":299}}");
        when(webhookEventRepository.findByEventId("evt_fail")).thenReturn(Optional.empty());
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentWebhookResponse response = service.processWebhook(validHeader(body), body);

        assertEquals("IGNORED", response.status());
        verifyNoInteractions(orderRepository, applicationEventPublisher);

        ArgumentCaptor<PaymentWebhookEvent> captor = ArgumentCaptor.forClass(PaymentWebhookEvent.class);
        verify(webhookEventRepository).saveAndFlush(captor.capture());
        assertEquals(WebhookProcessingStatus.IGNORED, captor.getValue().getProcessingStatus());
        assertEquals("payment.failed", captor.getValue().getEventType());
    }

    @Test
    void invalidSignatureFailsBeforePayloadParsing() {
        byte[] malformedBody = "{not-json".getBytes(StandardCharsets.UTF_8);

        assertThrows(InvalidWebhookSignatureException.class, () -> service.processWebhook("t=1,v1=bad", malformedBody));
        verifyNoInteractions(webhookEventRepository, orderRepository, applicationEventPublisher);
    }

    @Test
    void rejectsMalformedPayloadAndMissingFieldsWhenSignatureIsValid() {
        for (String json : new String[]{
                "{not-json",
                "{\"type\":\"payment.succeeded\"}",
                "{\"id\":\"evt_1\"}",
                "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}",
                "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"bad-uuid\",\"amount\":299}}",
                "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + UUID.randomUUID() + "\",\"amount\":-5}}"
        }) {
            byte[] body = jsonBytes(json);
            assertThrows(InvalidWebhookPayloadException.class, () -> service.processWebhook(validHeader(body), body));
        }
    }

    private static final class NoOpTransactionManager implements PlatformTransactionManager {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}
