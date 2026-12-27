package ru.vkr.rca.app.diagnosis.oneshot;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.domain.run.RunContext;
import ru.vkr.rca.app.domain.run.SourceStatus;

/** Снимок входа S2: сколько сырых рядов и строк логов вошло в запрос. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record NaiveContext(Map<String, SourceStatus> sources, long fixedTokens, int metricSeries, int metricSeriesPacked, int logLines,
        int logLinesPacked, String prompt, RcaProperties.Naive settings, long estimatedInputTokens) implements RunContext {
}
