package com.tomatolive.modules.support.service;

import com.tomatolive.modules.support.dto.DelayClassification;
import com.tomatolive.modules.support.dto.GeneratedAnswer;
import com.tomatolive.modules.support.dto.OrderDiagnostics;

/**
 * Generates grounded customer support answers strictly from verified backend diagnostics.
 */
public interface SupportAnswerGenerator {

    GeneratedAnswer generateAnswer(
            String question,
            OrderDiagnostics diagnostics,
            DelayClassification classification
    );
}
