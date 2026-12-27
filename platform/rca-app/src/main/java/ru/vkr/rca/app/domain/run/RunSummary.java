package ru.vkr.rca.app.domain.run;

import java.time.Instant;
import java.util.List;

import ru.vkr.rca.app.domain.evaluation.StepHit;

/** Строка сводки: запуск, его оценка и счётчики ссылок. Поля оценки пусты, если запуск был без карточки. */
public record RunSummary(String runId, String incident, String scenario, String split, String strategy, String series, String model,
        RecordedConditions conditions, Instant startedAt, StopReason stopReason, RunError error, List<String> services, String cause,
        List<String> truthServices, String truthCause, Boolean hitAt1, Boolean hitAt3, Boolean causeAt1, List<StepHit> byStep,
        long inputTokens, long outputTokens, int llmRequests, Double seconds, int refs, int refsExist, int refsOnTopic) {
}
