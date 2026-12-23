package com.tomatolive.modules.support.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SupportAskRequestTest {

    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    @Test
    void doesNotAcceptCustomerIdOrUserIdFields() {
        boolean hasIdentityField = Arrays.stream(SupportAskRequest.class.getDeclaredFields())
                .anyMatch(field -> {
                    String name = field.getName().toLowerCase();
                    return name.equals("customerid") || name.equals("userid");
                });
        assertFalse(hasIdentityField);
    }

    @Test
    void allowsOptionalOrderIdWithValidQuestion() {
        SupportAskRequest request = new SupportAskRequest(null, "Where is my order?");
        Set<ConstraintViolation<SupportAskRequest>> violations = validator.validate(request);

        assertNull(request.getOrderId());
        assertTrue(violations.isEmpty());

        UUID orderId = UUID.randomUUID();
        SupportAskRequest withOrderId = new SupportAskRequest(orderId, "Why is my order late?");
        assertEquals(orderId, withOrderId.getOrderId());
        assertTrue(validator.validate(withOrderId).isEmpty());
    }

    @Test
    void rejectsNullOrBlankQuestion() {
        assertFalse(validator.validate(new SupportAskRequest(null, null)).isEmpty());
        assertFalse(validator.validate(new SupportAskRequest(null, "")).isEmpty());
        assertFalse(validator.validate(new SupportAskRequest(null, "   ")).isEmpty());
    }

    @Test
    void enforcesMaxQuestionLengthOf500Characters() {
        String exactly500 = "a".repeat(500);
        assertTrue(validator.validate(new SupportAskRequest(null, exactly500)).isEmpty());

        String overLimit = "a".repeat(501);
        Set<ConstraintViolation<SupportAskRequest>> violations =
                validator.validate(new SupportAskRequest(null, overLimit));
        assertFalse(violations.isEmpty());
        assertTrue(violations.stream().anyMatch(v -> v.getMessage().contains("500")));
    }
}
