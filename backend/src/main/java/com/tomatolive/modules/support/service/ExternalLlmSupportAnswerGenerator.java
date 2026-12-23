package com.tomatolive.modules.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.modules.support.config.SupportProperties;
import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.DispatchDiagnostics;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.NearbyRiderAvailability;
import com.tomatolive.modules.support.dto.OrderDiagnostics;
import com.tomatolive.modules.support.dto.PaymentDiagnostics;
import com.tomatolive.modules.tracking.dto.OrderTrackingSnapshot;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Hybrid answer generator that delegates to an optional OpenAI-compatible external LLM when
 * explicitly enabled and configured, and safely falls back to
 * {@link DeterministicSupportAnswerGenerator} on any missing config, timeout, HTTP error,
 * malformed response, or invalid content. Never logs API keys, headers, or sensitive data.
 */
@Component
@Primary
public class ExternalLlmSupportAnswerGenerator implements SupportAnswerGenerator {

    private static final Logger log = LoggerFactory.getLogger(ExternalLlmSupportAnswerGenerator.class);
    private static final int MAX_ANSWER_LENGTH = 2000;

    private static final String SYSTEM_PROMPT =
            "You are a customer support assistant for Tomato Live. "
                    + "Answer strictly using the verified JSON facts supplied in the user message. "
                    + "Never invent order status, ETA, timestamps, rider details, or locations. "
                    + "If a value is null or unavailable, state that clearly. "
                    + "Keep the response concise (2 to 4 sentences).";

    private final SupportProperties properties;
    private final DeterministicSupportAnswerGenerator deterministicGenerator;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    @Autowired
    public ExternalLlmSupportAnswerGenerator(
            SupportProperties properties,
            DeterministicSupportAnswerGenerator deterministicGenerator,
            ObjectMapper objectMapper
    ) {
        this(properties, deterministicGenerator, objectMapper, buildRestClient(properties.getAiTimeoutMs()));
    }

    public ExternalLlmSupportAnswerGenerator(
            SupportProperties properties,
            DeterministicSupportAnswerGenerator deterministicGenerator,
            ObjectMapper objectMapper,
            RestClient restClient
    ) {
        this.properties = properties;
        this.deterministicGenerator = deterministicGenerator;
        this.objectMapper = objectMapper;
        this.restClient = restClient;
    }

    @Override
    public GeneratedAnswer generateAnswer(
            String question,
            OrderDiagnostics diagnostics,
            DelayClassification classification
    ) {
        if (!properties.isAiConfigured()) {
            return deterministicGenerator.generateAnswer(question, diagnostics, classification);
        }

        try {
            String userPrompt = buildSanitizedPrompt(question, diagnostics, classification);
            Map<String, Object> requestBody = Map.of(
                    "model", properties.getAiModel(),
                    "temperature", 0,
                    "messages", List.of(
                            Map.of("role", "system", "content", SYSTEM_PROMPT),
                            Map.of("role", "user", "content", userPrompt)
                    )
            );

            String rawResponse = restClient.post()
                    .uri(properties.getAiApiUrl())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getAiApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);

            String content = extractAndValidateContent(rawResponse);
            if (content == null) {
                log.warn("External AI returned blank, malformed, or oversized answer; falling back to deterministic generator");
                return deterministicGenerator.generateAnswer(question, diagnostics, classification);
            }

            return new GeneratedAnswer(content, GeneratedAnswer.SOURCE_LLM);
        } catch (RestClientResponseException ex) {
            log.warn("External AI returned HTTP {}; falling back to deterministic generator", ex.getStatusCode().value());
            return deterministicGenerator.generateAnswer(question, diagnostics, classification);
        } catch (ResourceAccessException ex) {
            log.warn("External AI request timed out or failed to connect; falling back to deterministic generator");
            return deterministicGenerator.generateAnswer(question, diagnostics, classification);
        } catch (RuntimeException ex) {
            log.warn("External AI response processing failed ({}); falling back to deterministic generator",
                    ex.getClass().getSimpleName());
            return deterministicGenerator.generateAnswer(question, diagnostics, classification);
        }
    }

    private String buildSanitizedPrompt(
            String question,
            OrderDiagnostics diagnostics,
            DelayClassification classification
    ) {
        Map<String, Object> facts = new LinkedHashMap<>();
        OrderTrackingSnapshot snapshot = diagnostics != null ? diagnostics.trackingSnapshot() : null;
        if (snapshot != null) {
            facts.put("orderId", snapshot.orderId());
            facts.put("orderStatus", snapshot.status());
            facts.put("riderAssigned", snapshot.assignedRiderId() != null);
            facts.put("riderOnline", snapshot.riderOnline());
            facts.put("restaurantLocationConfigured", snapshot.restaurantLocation() != null);
            if (snapshot.eta() != null) {
                facts.put("etaMinutes", snapshot.eta().etaMinutes());
                facts.put("etaPhase", snapshot.eta().etaPhase());
                facts.put("distanceKm", snapshot.eta().distanceKm());
            }
        }

        PaymentDiagnostics payment = diagnostics != null ? diagnostics.payment() : null;
        if (payment != null) {
            facts.put("paymentStatus", payment.paymentStatus());
            facts.put("paymentWebhookCount", payment.webhookEventCount());
            facts.put("latestPaymentWebhookStatus", payment.latestProcessingStatus());
        }

        DispatchDiagnostics dispatch = diagnostics != null ? diagnostics.dispatch() : null;
        if (dispatch != null) {
            Map<String, Object> offerSummary = new LinkedHashMap<>();
            offerSummary.put("total", dispatch.totalOffers());
            offerSummary.put("pending", dispatch.pendingOffers());
            offerSummary.put("accepted", dispatch.acceptedOffers());
            offerSummary.put("rejected", dispatch.rejectedOffers());
            offerSummary.put("expired", dispatch.expiredOffers());
            facts.put("dispatchOffers", offerSummary);
        }

        NearbyRiderAvailability nearby = diagnostics != null ? diagnostics.nearbyRiders() : null;
        if (nearby != null && nearby.checked()) {
            facts.put("nearbyOnlineRiderCount", nearby.onlineRiderCount());
            facts.put("searchRadiusKm", nearby.searchRadiusKm());
        }

        if (classification != null) {
            facts.put("delayReason", classification.reason());
            facts.put("delaySeverity", classification.severity());
            facts.put("delaySummary", classification.summary());
            facts.put("delayEvidence", classification.evidence());
        }

        try {
            String factsJson = objectMapper.writeValueAsString(facts);
            return "Customer question: " + question + "\n\nVerified order facts (JSON):\n" + factsJson;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize sanitized support facts.", ex);
        }
    }

    private String extractAndValidateContent(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(rawResponse);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (!contentNode.isTextual()) {
                return null;
            }
            String trimmed = contentNode.asText().trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_ANSWER_LENGTH) {
                return null;
            }
            return trimmed;
        } catch (Exception ex) {
            return null;
        }
    }

    private static RestClient buildRestClient(long timeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofMillis(timeoutMs);
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }
}
