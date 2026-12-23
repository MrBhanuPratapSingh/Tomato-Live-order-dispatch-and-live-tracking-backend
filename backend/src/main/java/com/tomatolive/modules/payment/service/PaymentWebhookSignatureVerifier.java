package com.tomatolive.modules.payment.service;

import com.tomatolive.modules.payment.config.PaymentProperties;
import com.tomatolive.modules.payment.exception.InvalidWebhookSignatureException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Verifies {@code X-Signature: t=<unix_seconds>,v1=<hex_hmac_sha256>} against the exact raw
 * request body using constant-time byte comparison and replay timestamp tolerance.
 * Never logs secrets, signatures, or raw header values.
 */
@Component
public class PaymentWebhookSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int EXPECTED_SIGNATURE_BYTES = 32;
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    private final PaymentProperties properties;
    private final Clock clock;

    @Autowired
    public PaymentWebhookSignatureVerifier(PaymentProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public PaymentWebhookSignatureVerifier(PaymentProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Validates secret configuration, header structure, replay timestamp tolerance, and
     * HMAC-SHA256 signature over {@code "<timestamp>." + rawBody}.
     */
    public void verify(String signatureHeader, byte[] rawBody) {
        if (!properties.isWebhookSecretConfigured()) {
            throw new InvalidWebhookSignatureException("Webhook signature verification is not configured.");
        }
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new InvalidWebhookSignatureException("Missing X-Signature header.");
        }
        if (rawBody == null) {
            throw new InvalidWebhookSignatureException("Missing raw webhook request body.");
        }

        ParsedSignature parsed = parseHeader(signatureHeader);
        validateTimestamp(parsed.timestampEpochSeconds());

        byte[] expectedMac = computeHmac(parsed.timestampRaw(), rawBody, properties.getWebhookSecret());
        boolean matched = false;
        for (byte[] candidateMac : parsed.signatures()) {
            if (MessageDigest.isEqual(expectedMac, candidateMac)) {
                matched = true;
            }
        }
        if (!matched) {
            throw new InvalidWebhookSignatureException("Invalid webhook signature.");
        }
    }

    private ParsedSignature parseHeader(String header) {
        String[] parts = header.split(",", -1);
        String timestampRaw = null;
        long timestampSeconds = 0L;
        List<byte[]> signatures = new ArrayList<>();

        for (String rawPart : parts) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                throw new InvalidWebhookSignatureException("Malformed X-Signature header.");
            }
            int eqIndex = part.indexOf('=');
            if (eqIndex <= 0 || eqIndex == part.length() - 1) {
                throw new InvalidWebhookSignatureException("Malformed X-Signature header.");
            }
            String key = part.substring(0, eqIndex).trim();
            String value = part.substring(eqIndex + 1).trim();

            if ("t".equals(key)) {
                if (timestampRaw != null || !isAllAsciiDigits(value)) {
                    throw new InvalidWebhookSignatureException("Invalid timestamp in X-Signature header.");
                }
                try {
                    timestampSeconds = Long.parseLong(value);
                } catch (NumberFormatException ex) {
                    throw new InvalidWebhookSignatureException("Invalid timestamp in X-Signature header.");
                }
                timestampRaw = value;
            } else if ("v1".equals(key)) {
                signatures.add(decodeHexSignature(value));
            }
        }

        if (timestampRaw == null || signatures.isEmpty()) {
            throw new InvalidWebhookSignatureException("X-Signature header must include t and v1 values.");
        }
        return new ParsedSignature(timestampRaw, timestampSeconds, signatures);
    }

    private void validateTimestamp(long timestampSeconds) {
        long nowSeconds = clock.instant().getEpochSecond();
        long toleranceSeconds = properties.getWebhookToleranceSeconds();
        // Guard against long overflow when subtracting untrusted timestamps.
        if (timestampSeconds < nowSeconds - toleranceSeconds || timestampSeconds > nowSeconds + toleranceSeconds) {
            throw new InvalidWebhookSignatureException("Webhook signature timestamp is outside the allowed tolerance.");
        }
    }

    private byte[] decodeHexSignature(String hex) {
        if (hex.length() != EXPECTED_SIGNATURE_BYTES * 2) {
            throw new InvalidWebhookSignatureException("Invalid v1 signature length.");
        }
        try {
            return HEX_FORMAT.parseHex(hex);
        } catch (IllegalArgumentException ex) {
            throw new InvalidWebhookSignatureException("Invalid v1 signature encoding.");
        }
    }

    private byte[] computeHmac(String timestampRaw, byte[] rawBody, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            mac.update((timestampRaw + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(rawBody);
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HMAC-SHA256 signature verification failed to initialize.", ex);
        }
    }

    private boolean isAllAsciiDigits(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private record ParsedSignature(String timestampRaw, long timestampEpochSeconds, List<byte[]> signatures) {
    }
}
