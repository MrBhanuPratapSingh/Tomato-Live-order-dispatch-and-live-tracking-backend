package com.tomatolive.modules.auth.exception;

/**
 * Thrown when attempting to register an account with an email address that is already in use.
 */
public class EmailAlreadyExistsException extends RuntimeException {

    public EmailAlreadyExistsException(String email) {
        super("An account with email '" + email + "' already exists.");
    }

    public EmailAlreadyExistsException(String email, Throwable cause) {
        super("An account with email '" + email + "' already exists.", cause);
    }
}
