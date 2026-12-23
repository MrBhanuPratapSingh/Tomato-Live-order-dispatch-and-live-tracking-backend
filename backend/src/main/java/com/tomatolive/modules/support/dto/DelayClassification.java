package com.tomatolive.modules.support.dto;

import com.tomatolive.modules.support.enums.DelayReason;
import java.util.List;

/**
 * Structured delay classification grounded in verified backend order, payment, dispatch, and location facts.
 */
public record DelayClassification(
        DelayReason reason,
        String severity,
        String summary,
        List<String> evidence
) {
    public DelayClassification {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
