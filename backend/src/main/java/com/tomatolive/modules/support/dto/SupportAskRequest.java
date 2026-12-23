package com.tomatolive.modules.support.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * Request payload for {@code POST /api/support/ask}.
 * Caller identity is always taken from the authenticated JWT principal, never from this payload.
 */
public class SupportAskRequest {

    private UUID orderId;

    @NotBlank(message = "Question is required")
    @Size(max = 500, message = "Question must not exceed 500 characters")
    private String question;

    public SupportAskRequest() {
    }

    public SupportAskRequest(UUID orderId, String question) {
        this.orderId = orderId;
        this.question = question;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public void setOrderId(UUID orderId) {
        this.orderId = orderId;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }
}
