package ru.vkr.rca.app.storage;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import ru.vkr.rca.app.domain.run.StepCall;

/** Колонка run_step.details. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record StepDetails(Long estimatedInputTokens, String thought, String finishReason, String nextCheck, List<StepCall> toolCalls) {
}
