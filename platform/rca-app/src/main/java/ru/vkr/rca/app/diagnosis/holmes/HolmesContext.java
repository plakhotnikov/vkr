package ru.vkr.rca.app.diagnosis.holmes;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import ru.vkr.rca.app.domain.run.RunContext;

/** Снимок S6: вопрос, отчёт текстом и отдельный расход на перевод отчёта в H. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record HolmesContext(String prompt, String report, String finishReason, Normalizer normalizer) implements RunContext {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Normalizer(long inputTokens, long outputTokens, double seconds) {
    }
}
