package com.tomatolive.modules.payment.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.GlobalExceptionHandler;
import com.tomatolive.config.CorsConfig;
import com.tomatolive.config.SecurityConfig;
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
import com.tomatolive.security.CustomUserDetailsService;
import com.tomatolive.security.JwtAuthenticationFilter;
import com.tomatolive.security.JwtService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@WebMvcTest(PaymentWebhookController.class)
@Import({
        SecurityConfig.class,
        CorsConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        PaymentWebhookControllerTest.WebhookTestConfig.class
})
class PaymentWebhookControllerTest {

    private static final String TEST_SECRET = "controller-test-webhook-secret";
    private static final Instant NOW = Instant.parse("2026-12-23T19:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderRepository orderRepository;

    @MockitoBean
    private PaymentWebhookEventRepository webhookEventRepository;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    private String sign(long timestampSeconds, byte[] rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestampSeconds + ".").getBytes(StandardCharsets.UTF_8));
        return "t=" + timestampSeconds + ",v1=" + HexFormat.of().formatHex(mac.doFinal(rawBody));
    }

    @Test
    void accessibleWithoutJwtWhenSignatureIsValidOverExactRawWhitespace() throws Exception {
        UUID orderId = UUID.randomUUID();
        byte[] rawBody = ("{  \"id\" : \"evt_ctrl_1\", \"type\" : \"payment.succeeded\", \"data\" : { \"order_id\" : \""
                + orderId + "\", \"amount\" : 299 }  }").getBytes(StandardCharsets.UTF_8);

        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.PLACED,
                new BigDecimal("299.00"), "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        order.setPaymentStatus(PaymentStatus.PENDING);

        when(webhookEventRepository.findByEventId("evt_ctrl_1")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.saveAndFlush(order)).thenReturn(order);
        when(webhookEventRepository.saveAndFlush(any(PaymentWebhookEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(PaymentWebhookController.SIGNATURE_HEADER, sign(NOW.getEpochSecond(), rawBody))
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.orderId").value(orderId.toString()));
    }

    @Test
    void rejectsMissingSignatureAndInvalidSignatureAndExpiredTimestampWith401() throws Exception {
        byte[] rawBody = "{\"id\":\"evt_bad\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        byte[] tamperedWhitespace = "{ \"id\":\"evt_bad\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(PaymentWebhookController.SIGNATURE_HEADER, sign(NOW.getEpochSecond(), rawBody))
                        .content(tamperedWhitespace))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(PaymentWebhookController.SIGNATURE_HEADER, sign(NOW.getEpochSecond() - 600, rawBody))
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void returns400ForMalformedJsonWithValidSignature() throws Exception {
        byte[] malformed = "{bad-json".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(PaymentWebhookController.SIGNATURE_HEADER, sign(NOW.getEpochSecond(), malformed))
                        .content(malformed))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void returns409ForAmountMismatchAnd404ForUnknownOrder() throws Exception {
        UUID orderId = UUID.randomUUID();
        Order order = new Order(UUID.randomUUID(), UUID.randomUUID(), OrderStatus.PLACED,
                new BigDecimal("299.00"), "221B Baker St", 28.6139, 77.2090);
        order.setId(orderId);
        byte[] mismatchBody = ("{\"id\":\"evt_409\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":100}}").getBytes(StandardCharsets.UTF_8);

        when(webhookEventRepository.findByEventId("evt_409")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(PaymentWebhookController.SIGNATURE_HEADER, sign(NOW.getEpochSecond(), mismatchBody))
                        .content(mismatchBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        UUID unknownOrderId = UUID.randomUUID();
        byte[] unknownBody = ("{\"id\":\"evt_404\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + unknownOrderId + "\",\"amount\":299}}").getBytes(StandardCharsets.UTF_8);
        when(webhookEventRepository.findByEventId("evt_404")).thenReturn(Optional.empty());
        when(orderRepository.findByIdForUpdate(unknownOrderId)).thenReturn(Optional.empty());

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(PaymentWebhookController.SIGNATURE_HEADER, sign(NOW.getEpochSecond(), unknownBody))
                        .content(unknownBody))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @TestConfiguration
    static class WebhookTestConfig {

        @Bean
        PaymentWebhookService paymentWebhookService(
                PaymentWebhookEventRepository webhookEventRepository,
                OrderRepository orderRepository,
                ApplicationEventPublisher eventPublisher,
                ObjectMapper objectMapper
        ) {
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            PaymentWebhookSignatureVerifier verifier = new PaymentWebhookSignatureVerifier(
                    new PaymentProperties(TEST_SECRET, 300),
                    clock
            );
            PlatformTransactionManager txManager = new PlatformTransactionManager() {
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
            };
            return new PaymentWebhookServiceImpl(
                    verifier,
                    webhookEventRepository,
                    orderRepository,
                    eventPublisher,
                    objectMapper,
                    txManager,
                    clock
            );
        }
    }
}
