package com.tomatolive.modules.auth.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class PasswordServiceTest {

    private final PasswordService passwordService = new PasswordService(new BCryptPasswordEncoder());

    @Test
    void encodePasswordProducesDifferentHashedValue() {
        String rawPassword = "SamplePassword123!";
        String encodedPassword = passwordService.encodePassword(rawPassword);

        assertNotNull(encodedPassword);
        assertNotEquals(rawPassword, encodedPassword);
        assertTrue(encodedPassword.startsWith("$2"));
    }

    @Test
    void matchesReturnsTrueForCorrectRawPassword() {
        String rawPassword = "SamplePassword123!";
        String encodedPassword = passwordService.encodePassword(rawPassword);

        assertTrue(passwordService.matches(rawPassword, encodedPassword));
    }

    @Test
    void matchesReturnsFalseForIncorrectRawPassword() {
        String encodedPassword = passwordService.encodePassword("SamplePassword123!");

        assertFalse(passwordService.matches("WrongPassword123!", encodedPassword));
    }
}
