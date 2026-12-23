package com.tomatolive.modules.auth.exception;

/**
 * Thrown when authentication fails.
 * Always uses a generic message so callers cannot tell whether the email or password was wrong.
 */
public class InvalidCredentialsException extends RuntimeException {

    public static final String DEFAULT_MESSAGE = "Invalid email or password.";

    public InvalidCredentialsException() {
        super(DEFAULT_MESSAGE);
    }
}
