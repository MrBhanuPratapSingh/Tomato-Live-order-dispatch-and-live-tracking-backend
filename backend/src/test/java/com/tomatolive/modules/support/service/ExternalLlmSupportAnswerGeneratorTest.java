package com.tomatolive.modules.support.service;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.modules.order.enums.OrderStatus;
import com.tomatolive.modules.order.enums.PaymentStatus;
import com.tomatolive.modules.support.config.SupportProperties;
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
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ExternalLlmSupportAnswerGeneratorTest {

    private static final String AI_URL = "https://mock-llm.example/v1/chat/completions";
    private static final String FAKE_API_KEY = "fake-test-api-key";
    private static final Instant NOW = Instant.parse("2026-12-23T20:00:00Z");

    private DeterministicSupportAnswerGenerator deterministicGenerator;
    private ObjectMapper objectMapper;
    private UUID secretRiderId;
    private OrderDiagnostics sampleDiagnostics;
    private DelayClassification sampleClassification;

    @BeforeEach
    void setUp() {
        deterministicGenerator = new DeterministicSupportAnswerGenerator();
        objectMapper = new ObjectMapper();
        secretRiderId = UUID.randomUUID();
        sampleDiagnostics = new OrderDiagnostics(
                new OrderTrackingSnapshot(
                        UUID.randomUUID(), OrderStatus.PICKED_UP, secretRiderId, true, null,
                        new LocationPointDto(28.6139, 77.2090),
                        new LocationPointDto(28.6319, 77.2090),
                        new EtaInfoDto(8, 2.0, EtaPhase.TO_DESTINATION, "HAVERSINE_ESTIMATE"),
                        NOW, NOW, 0L
                ),
                new PaymentDiagnostics(PaymentStatus.PAID, 1, "payment.succeeded", null, NOW, NOW, List.of()),
                new DispatchDiagnostics(1, 0, 1, 0, 0, true, NOW, null, List.of()),
                new NearbyRiderAvailability(false, null, 5.0, 20, List.of()),
                null,
                List.of(SupportToolService.TOOL_TRACKING_SNAPSHOT)
        );
        sampleClassification = new DelayClassification(DelayReason.ON_TRACK, "NONE", "Progressing normally.", List.of());
    }

    private RestClient.Builder newBuilder() {
        return RestClient.builder();
    }

    @Test
    void doesNotCallExternalApiWhenAiIsDisabledOrApiKeyMissing() {
        RestClient.Builder disabledBuilder = newBuilder();
        MockRestServiceServer disabledServer = MockRestServiceServer.bindTo(disabledBuilder).build();
        ExternalLlmSupportAnswerGenerator disabled = new ExternalLlmSupportAnswerGenerator(
                new SupportProperties(false, AI_URL, FAKE_API_KEY, "test-model", 5000, 20, 5, 10, 30),
                deterministicGenerator, objectMapper, disabledBuilder.build()
        );
        GeneratedAnswer disabledResult = disabled.generateAnswer("Where is my order?", sampleDiagnostics, sampleClassification);
        assertEquals(GeneratedAnswer.SOURCE_DETERMINISTIC, disabledResult.answerSource());
        disabledServer.verify();

        RestClient.Builder noKeyBuilder = newBuilder();
        MockRestServiceServer noKeyServer = MockRestServiceServer.bindTo(noKeyBuilder).build();
        ExternalLlmSupportAnswerGenerator noKey = new ExternalLlmSupportAnswerGenerator(
                new SupportProperties(true, AI_URL, "", "test-model", 5000, 20, 5, 10, 30),
                deterministicGenerator, objectMapper, noKeyBuilder.build()
        );
        GeneratedAnswer noKeyResult = noKey.generateAnswer("Where is my order?", sampleDiagnostics, sampleClassification);
        assertEquals(GeneratedAnswer.SOURCE_DETERMINISTIC, noKeyResult.answerSource());
        noKeyServer.verify();
    }

    @Test
    void returnsLlmAnswerWhenEnabledAndSendsSanitizedFactsOnly() {
        RestClient.Builder builder = newBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(AI_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + FAKE_API_KEY))
                .andExpect(content().string(containsString("PICKED_UP")))
                .andExpect(content().string(not(containsString(secretRiderId.toString()))))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"content\":\"Your order is picked up and approximately 8 minutes away.\"}}]}",
                        MediaType.APPLICATION_JSON
                ));

        ExternalLlmSupportAnswerGenerator generator = new ExternalLlmSupportAnswerGenerator(
                new SupportProperties(true, AI_URL, FAKE_API_KEY, "test-model", 5000, 20, 5, 10, 30),
                deterministicGenerator, objectMapper, builder.build()
        );

        GeneratedAnswer result = generator.generateAnswer("Where is my order?", sampleDiagnostics, sampleClassification);
        assertEquals(GeneratedAnswer.SOURCE_LLM, result.answerSource());
        assertEquals("Your order is picked up and approximately 8 minutes away.", result.answer());
        server.verify();
    }

    @Test
    void fallsBackToDeterministicAnswerOnTimeout4295xxMalformedAndInvalidContent() {
        SupportProperties enabledProps = new SupportProperties(true, AI_URL, FAKE_API_KEY, "test-model", 2000, 20, 5, 10, 30);

        // Timeout
        assertFallback(enabledProps, server ->
                server.expect(requestTo(AI_URL)).andRespond(withException(new SocketTimeoutException("read timed out"))));
        // HTTP 429
        assertFallback(enabledProps, server ->
                server.expect(requestTo(AI_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)));
        // HTTP 500
        assertFallback(enabledProps, server ->
                server.expect(requestTo(AI_URL)).andRespond(withServerError()));
        // Malformed JSON
        assertFallback(enabledProps, server ->
                server.expect(requestTo(AI_URL)).andRespond(withSuccess("{bad-json", MediaType.APPLICATION_JSON)));
        // Blank answer content
        assertFallback(enabledProps, server ->
                server.expect(requestTo(AI_URL)).andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"   \"}}]}", MediaType.APPLICATION_JSON)));
        // Oversized content (> 2000 chars)
        assertFallback(enabledProps, server ->
                server.expect(requestTo(AI_URL)).andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"content\":\"" + "x".repeat(2001) + "\"}}]}",
                        MediaType.APPLICATION_JSON
                )));
    }

    private void assertFallback(
            SupportProperties props,
            java.util.function.Consumer<MockRestServiceServer> stubber
    ) {
        RestClient.Builder builder = newBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        stubber.accept(server);

        ExternalLlmSupportAnswerGenerator generator =
                new ExternalLlmSupportAnswerGenerator(props, deterministicGenerator, objectMapper, builder.build());

        GeneratedAnswer result = generator.generateAnswer("Where is my order?", sampleDiagnostics, sampleClassification);
        assertEquals(GeneratedAnswer.SOURCE_DETERMINISTIC, result.answerSource());
        assertTrue(result.answer().contains("PICKED_UP"));
        server.verify();
    }
}
