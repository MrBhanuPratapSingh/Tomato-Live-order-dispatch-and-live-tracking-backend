package com.tomatolive.modules.support.dto;

/**
 * Generated customer-facing support answer paired with the source that produced it.
 */
public record GeneratedAnswer(
        String answer,
        String answerSource
) {
    public static final String SOURCE_DETERMINISTIC = "DETERMINISTIC";
    public static final String SOURCE_LLM = "LLM";
}
