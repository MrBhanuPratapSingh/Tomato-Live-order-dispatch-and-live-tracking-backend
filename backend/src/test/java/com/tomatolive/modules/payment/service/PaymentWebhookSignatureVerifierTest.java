package com.tomatolive.modules.payment.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tomatolive.modules.payment.config.PaymentProperties;
import com.tomatolive.modules.payment.exception.InvalidWebhookSignatureException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaymentWebhookSignatureVerifierTest {

    private static final String TEST_SECRET = "unit-test-webhook-secret";
    private static final Instant NOW = Instant.parse("2026-12-23T19:00:00Z");
    private static final long TOLERANCE_SECONDS = 300L;

    private PaymentWebhookSignatureVerifier verifier;

    @BeforeEach
    void setUp() {
        verifier = new PaymentWebhookSignatureVerifier(
                new PaymentProperties(TEST_SECRET, TOLERANCE_SECONDS),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    static String sign(String secret, long timestampSeconds, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestampSeconds + ".").getBytes(StandardCharsets.UTF_8));
            return "t=" + timestampSeconds + ",v1=" + HexFormat.of().formatHex(mac.doFinal(rawBody));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void acceptsValidSignatureIncludingBoundaryTimestamps() {
        byte[] rawBody = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);

        assertDoesNotThrow(() -> verifier.verify(sign(TEST_SECRET, NOW.getEpochSecond(), rawBody), rawBody));
        assertDoesNotThrow(() -> verifier.verify(sign(TEST_SECRET, NOW.getEpochSecond() - TOLERANCE_SECONDS, rawBody), rawBody));
        assertDoesNotThrow(() -> verifier.verify(sign(TEST_SECRET, NOW.getEpochSecond() + TOLERANCE_SECONDS, rawBody), rawBody));
    }

    @Test
    void acceptsWhenOneOfMultipleV1SignaturesMatches() {
        byte[] rawBody = "{\"id\":\"evt_rot\"}".getBytes(StandardCharsets.UTF_8);
        long ts = NOW.getEpochSecond();
        String validPart = sign(TEST_SECRET, ts, rawBody).split(",")[1];
        String wrongHex = "0".repeat(64);
        String header = "t=" + ts + ",v1=" + wrongHex + "," + validPart;

        assertDoesNotThrow(() -> verifier.verify(header, rawBody));
    }

    @Test
    void rejectsInvalidSignatureAndModifiedWhitespace() {
        byte[] original = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);
        byte[] modifiedWhitespace = "{ \"id\": \"evt_1\", \"type\": \"payment.succeeded\" }".getBytes(StandardCharsets.UTF_8);
        String header = sign(TEST_SECRET, NOW.getEpochSecond(), original);

        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify(header, modifiedWhitespace));

        String wrongSecretHeader = sign("wrong-secret", NOW.getEpochSecond(), original);
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify(wrongSecretHeader, original));
    }

    @Test
    void failsClosedWhenSecretIsMissing() {
        PaymentWebhookSignatureVerifier unconfigured = new PaymentWebhookSignatureVerifier(
                new PaymentProperties("", TOLERANCE_SECONDS),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        String header = sign(TEST_SECRET, NOW.getEpochSecond(), body);

        assertThrows(InvalidWebhookSignatureException.class, () -> unconfigured.verify(header, body));
    }

    @Test
    void rejectsMissingAndMalformedHeaders() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long ts = NOW.getEpochSecond();

        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify(null, body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("   ", body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("t=" + ts, body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("v1=" + "a".repeat(64), body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("t=abc,v1=" + "a".repeat(64), body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("t=" + ts + ",v1=short", body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("t=" + ts + ",v1=" + "z".repeat(64), body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("t=" + ts + ",t=" + ts + ",v1=" + "a".repeat(64), body));
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify("malformed", body));
    }

    @Test
    void rejectsExpiredAndFutureTimestampsOutsideTolerance() {
        byte[] body = "{\"id\":\"evt_ts\"}".getBytes(StandardCharsets.UTF_8);

        String expired = sign(TEST_SECRET, NOW.getEpochSecond() - TOLERANCE_SECONDS - 1, body);
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify(expired, body));

        String future = sign(TEST_SECRET, NOW.getEpochSecond() + TOLERANCE_SECONDS + 1, body);
        assertThrows(InvalidWebhookSignatureException.class, () -> verifier.verify(future, body));
    }
}
