package com.tomatolive.common.dto;

import java.time.Instant;

public record HealthResponse(
        String status,
        String service,
        String version,
        String environment,
        Instant timestamp
) {
}
