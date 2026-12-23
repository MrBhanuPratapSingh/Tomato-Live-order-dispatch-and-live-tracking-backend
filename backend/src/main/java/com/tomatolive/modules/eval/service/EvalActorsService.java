package com.tomatolive.modules.eval.service;

import com.tomatolive.modules.eval.dto.EvalActorsRequest;
import com.tomatolive.modules.eval.dto.EvalActorsResponse;

/**
 * Creates seeded evaluator actors (riders, restaurants, customers) when {@code EVAL_ENABLED=true}.
 */
public interface EvalActorsService {

    EvalActorsResponse provisionActors(EvalActorsRequest request);
}
