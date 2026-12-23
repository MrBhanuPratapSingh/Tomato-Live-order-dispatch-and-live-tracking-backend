package com.tomatolive.modules.payment.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/**
 * Inbound payment webhook payload shape:
 * {@code {"id":"...","type":"payment.succeeded","data":{"order_id":"...","amount":299}}}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentWebhookPayload(
        @JsonProperty("id") String id,
        @JsonProperty("type") String type,
        @JsonProperty("data") PaymentData data
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentData(
            @JsonProperty("order_id") String orderId,
            @JsonProperty("amount") BigDecimal amount
    ) {
    }
}
