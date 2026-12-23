package com.tomatolive.modules.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.modules.order.entity.Order;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.order.repository.OrderRepository;
import com.tomatolive.modules.payment.config.PaymentProperties;
import com.tomatolive.modules.payment.entity.PaymentWebhookEvent;
import com.tomatolive.modules.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.modules.payment.service.PaymentWebhookService;
import com.tomatolive.modules.payment.service.PaymentWebhookServiceImpl;
import com.tomatolive.modules.payment.service.PaymentWebhookSignatureVerifier;
import com.tomatolive.modules.rider.service.RiderLocationService;
import com.tomatolive.modules.tracking.config.TrackingProperties;
import com.tomatolive.modules.tracking.dto.EtaInfoDto;
import com.tomatolive.modules.tracking.dto.LocationPointDto;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import com.tomatolive.modules.tracking.enums.EtaPhase;
import com.tomatolive.modules.tracking.listener.TrackingEventListener;
import com.tomatolive.modules.tracking.service.EtaCalculator;
import com.tomatolive.modules.tracking.service.OrderTrackingHub;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class PaymentWebhookAfterCommitIntegrationTest {

    private static final String TEST_SECRET = "integration-test-webhook-secret";
    private static final Instant NOW = Instant.parse("2026-12-23T19:00:00Z");

    private AnnotationConfigApplicationContext context;
    private OrderRepository orderRepository;
    private PaymentWebhookEventRepository webhookEventRepository;
    private PaymentWebhookService webhookService;
    private RecordingHub hub;
    private RecordingTransactionManager txManager;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(TestConfig.class);
        orderRepository = context.getBean(OrderRepository.class);
        webhookEventRepository = context.getBean(PaymentWebhookEventRepository.class);
        webhookService = context.getBean(PaymentWebhookService.class);
        hub = context.getBean(RecordingHub.class);
        txManager = context.getBean(RecordingTransactionManager.class);

        reset(orderRepository, webhookEventRepository);
        hub.lastEmitter = null;
        txManager.failOnCommit = false;
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private String sign(byte[] rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((NOW.getEpochSecond() + ".").getBytes(StandardCharsets.UTF_8));
        return "t=" + NOW.getEpochSecond() + ",v1=" + HexFormat.of().formatHex(mac.doFinal(rawBody));
    }

    @Test
    void paymentSucceededPushesAcceptedSseEventOnlyAfterCommit() throws Exception {
        UUID orderId = UUID.randomUUID();
        hub.register(new OrderTrackingSnapshot(
                orderId, OrderStatus.PLACED, null, false, null,
                new LocationPointDto(28.6139, 77.2090),
                new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(null, null, EtaPhase.PREPARING, null),
                NOW, NOW, 0L
        ));
        assertEquals(1, hub.lastEmitter.events.size());

        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.PLACED,
                new BigDecimal("299.00"), "221B Baker St", 28.6319, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PENDING);

        byte[] body = ("{\"id\":\"evt_sse_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":299}}").getBytes(StandardCharsets.UTF_8);

        when(webhookEventRepository.findByEventId("evt_sse_1")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenAnswer(inv -> {
            assertEquals(1, hub.lastEmitter.events.size(), "SSE must not receive ACCEPTED before commit");
            return inv.getArgument(0);
        });
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        webhookService.processWebhook(sign(body), body);

        assertEquals(2, hub.lastEmitter.events.size());
        assertTrue(hub.lastEmitter.events.get(1).contains("event:order-status"));
        assertTrue(hub.lastEmitter.events.get(1).contains("\"status\":\"ACCEPTED\""));
    }

    @Test
    void commitFailureSuppressesSseOrderStatusEvent() throws Exception {
        UUID orderId = UUID.randomUUID();
        hub.register(new OrderTrackingSnapshot(
                orderId, OrderStatus.PLACED, null, false, null,
                new LocationPointDto(28.6139, 77.2090),
                new LocationPointDto(28.6319, 77.2090),
                new EtaInfoDto(null, null, EtaPhase.PREPARING, null),
                NOW, NOW, 0L
        ));

        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.PLACED,
                new BigDecimal("299.00"), "221B Baker St", 28.6319, 77.2090);
        order.setId(orderId);
        byte[] body = ("{\"id\":\"evt_sse_fail\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":299}}").getBytes(StandardCharsets.UTF_8);

        when(webhookEventRepository.findByEventId("evt_sse_fail")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        txManager.failOnCommit = true;

        assertThrows(RuntimeException.class, () -> webhookService.processWebhook(sign(body), body));
        assertEquals(1, hub.lastEmitter.events.size(), "Rolled-back payment must never emit SSE update");
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfig {

        @Bean
        RecordingTransactionManager transactionManager() {
            return new RecordingTransactionManager();
        }

        @Bean
        OrderRepository orderRepository() {
            return mock(OrderRepository.class);
        }

        @Bean
        PaymentWebhookEventRepository paymentWebhookEventRepository() {
            return mock(PaymentWebhookEventRepository.class);
        }

        @Bean
        RiderLocationService riderLocationService() {
            return mock(RiderLocationService.class);
        }

        @Bean
        TrackingProperties trackingProperties() {
            return new TrackingProperties(1.3, 25.0, 2, 0.1, 1800000L, 15000L, 10000L);
        }

        @Bean
        EtaCalculator etaCalculator(TrackingProperties properties) {
            return new EtaCalculator(properties);
        }

        @Bean
        RecordingHub orderTrackingHub(
                TrackingProperties properties,
                EtaCalculator etaCalculator,
                RiderLocationService riderLocationService
        ) {
            return new RecordingHub(properties, etaCalculator, riderLocationService);
        }

        @Bean
        TrackingEventListener trackingEventListener(OrderTrackingHub hub) {
            return new TrackingEventListener(hub);
        }

        @Bean
        PaymentWebhookService paymentWebhookService(
                PaymentWebhookEventRepository webhookEventRepository,
                OrderRepository orderRepository,
                ApplicationEventPublisher eventPublisher,
                RecordingTransactionManager txManager
        ) {
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            PaymentWebhookSignatureVerifier verifier = new PaymentWebhookSignatureVerifier(
                    new PaymentProperties(TEST_SECRET, 300),
                    clock
            );
            return new PaymentWebhookServiceImpl(
                    verifier,
                    webhookEventRepository,
                    orderRepository,
                    eventPublisher,
                    new ObjectMapper(),
                    txManager,
                    clock
            );
        }
    }

    static class RecordingHub extends OrderTrackingHub {
        RecordingEmitter lastEmitter;

        RecordingHub(TrackingProperties props, EtaCalculator eta, RiderLocationService riderLoc) {
            super(props, eta, riderLoc, Clock.fixed(NOW, ZoneOffset.UTC));
        }

        @Override
        protected SseEmitter createEmitter(long timeoutMs) {
            lastEmitter = new RecordingEmitter(timeoutMs);
            return lastEmitter;
        }
    }

    static class RecordingEmitter extends SseEmitter {
        final List<String> events = new CopyOnWriteArrayList<>();

        RecordingEmitter(Long timeout) {
            super(timeout);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            StringBuilder sb = new StringBuilder();
            for (ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
                Object data = part.getData();
                if (data instanceof OrderTrackingSnapshot s) {
                    sb.append("{\"status\":\"").append(s.status()).append("\"}");
                } else {
                    sb.append(data);
                }
            }
            events.add(sb.toString());
        }
    }

    static class RecordingTransactionManager extends AbstractPlatformTransactionManager {
        private final ThreadLocal<FakeTx> current = new ThreadLocal<>();
        boolean failOnCommit;

        RecordingTransactionManager() {
            setTransactionSynchronization(SYNCHRONIZATION_ALWAYS);
        }

        @Override
        protected Object doGetTransaction() throws TransactionException {
            FakeTx existing = current.get();
            return existing != null ? existing : new FakeTx();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) throws TransactionException {
            FakeTx tx = (FakeTx) transaction;
            tx.active = true;
            current.set(tx);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) throws TransactionException {
            if (failOnCommit) {
                throw new RuntimeException("Commit failed");
            }
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) throws TransactionException {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            ((FakeTx) transaction).active = false;
            current.remove();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) throws TransactionException {
            return ((FakeTx) transaction).active;
        }

        private static final class FakeTx {
            boolean active;
        }
    }
}
