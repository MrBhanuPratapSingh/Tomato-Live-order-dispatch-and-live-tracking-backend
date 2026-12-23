package com.tomatolive.modules.eval.dto;

import java.util.List;
import java.util.UUID;

/**
 * Response contract for {@code POST /api/eval/actors}.
 */
public record EvalActorsResponse(
        List<EvalRiderDto> riders,
        List<EvalActorDto> restaurants,
        List<EvalActorDto> customers
) {
    public record EvalRiderDto(UUID id, String token, int capacity) {
    }

    public record EvalActorDto(UUID id, String token) {
    }
}
