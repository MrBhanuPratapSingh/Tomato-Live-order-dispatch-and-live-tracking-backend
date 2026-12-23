package com.tomatolive.modules.eval.controller;

import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.modules.eval.dto.EvalActorsRequest;
import com.tomatolive.modules.eval.dto.EvalActorsResponse;
import com.tomatolive.modules.eval.service.EvalActorsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluator-only endpoint registered strictly when {@code EVAL_ENABLED=true}.
 */
@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true", matchIfMissing = false)
@Tag(name = "Evaluator", description = "Test actor provisioning endpoint (active only when EVAL_ENABLED=true)")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;

    public EvalActorsController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping("/actors")
    @Operation(
            summary = "Create seeded evaluator actors with JWTs and live locations",
            description = "Available only when EVAL_ENABLED=true. Creates unique riders, restaurants, and customers "
                    + "with BCrypt-hashed random passwords, signed JWTs, rider dispatch capacity profiles, "
                    + "online Redis rider locations, and restaurant pickup coordinates."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Actors provisioned",
                    content = @Content(schema = @Schema(implementation = EvalActorsResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid counts, coordinates, or rider_capacity",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<EvalActorsResponse> createActors(@Valid @RequestBody EvalActorsRequest request) {
        return ResponseEntity.ok(evalActorsService.provisionActors(request));
    }
}
