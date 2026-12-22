package com.tomatolive.common.controller;

import com.tomatolive.common.dto.HealthResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/health")
@Tag(name = "Health", description = "Application liveness check")
public class HealthController {

    private final String applicationName;
    private final String applicationVersion;
    private final String environment;

    public HealthController(
            @Value("${spring.application.name:tomato-live-backend}") String applicationName,
            @Value("${app.version:0.1.0}") String applicationVersion,
            @Value("${app.env:local}") String environment
    ) {
        this.applicationName = applicationName;
        this.applicationVersion = applicationVersion;
        this.environment = environment;
    }

    @GetMapping
    @Operation(summary = "Check API liveness", description = "Returns basic application status without requiring authentication.")
    public ResponseEntity<HealthResponse> health() {
        HealthResponse response = new HealthResponse(
                "UP",
                applicationName,
                applicationVersion,
                environment,
                Instant.now()
        );
        return ResponseEntity.ok(response);
    }
}
