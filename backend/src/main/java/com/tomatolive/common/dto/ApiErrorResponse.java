package com.tomatolive.common.dto;

import java.time.Instant;

/**
 * Standard JSON error payload returned by global exception handling.
 */
public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path
) {
}
