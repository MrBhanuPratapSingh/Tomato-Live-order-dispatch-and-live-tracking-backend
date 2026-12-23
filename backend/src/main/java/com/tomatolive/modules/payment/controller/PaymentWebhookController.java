package com.tomatolive.modules.payment.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.payment.dto.PaymentWebhookResponse;
import com.tomatolive.modules.payment.service.PaymentWebhookService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receives signed payment provider webhooks without JWT auth.
 * Signature verification is strictly enforced against the exact raw request bytes.
 */
@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "HMAC-verified payment webhook endpoint")
public class PaymentWebhookController {

    public static final String SIGNATURE_HEADER = "X-Signature";

    private final PaymentWebhookService paymentWebhookService;

    public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
        this.paymentWebhookService = paymentWebhookService;
    }

    @PostMapping("/webhook")
    @Operation(
            summary = "Process a signed payment webhook event",
            description = "Public endpoint authenticated strictly via X-Signature (t=<unix_seconds>,v1=<hex HMAC-SHA256>) "
                    + "computed over '<t>.<raw request body>'. Idempotent by event id."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Webhook processed, ignored, or safely deduplicated"),
            @ApiResponse(responseCode = "400", description = "Malformed JSON or missing/invalid payload fields",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing, malformed, invalid, or expired X-Signature",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Referenced order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Payment amount does not match order total",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<PaymentWebhookResponse> handleWebhook(
            @RequestHeader(value = SIGNATURE_HEADER, required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        PaymentWebhookResponse response = paymentWebhookService.processWebhook(signatureHeader, rawBody);
        return ResponseEntity.ok(response);
    }
}
