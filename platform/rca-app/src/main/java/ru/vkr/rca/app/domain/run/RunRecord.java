package ru.vkr.rca.app.domain.run;

import java.time.Instant;
import java.util.List;

import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.ReferenceCheck;
import ru.vkr.rca.app.domain.evaluation.Evaluation;
import ru.vkr.rca.app.domain.incident.Incident;

/**
 * Протокол запуска: снимок настроек, шаги с гипотезами, вызовы, расход, ответ, причина остановки.
 *
 * @param scenario карточка, если ответ сравнивался с эталоном
 * @param series метка серии экспериментов
 * @param answer null — ответа нет
 * @param referenceChecks null — ссылки не проверялись (S1 или нет ответа)
 * @param evaluation null — запуск без карточки
 * @param error null — запуск удачный
 */
public record RunRecord(String runId, Incident incident, String scenario, String strategy, String series, RecordedConditions conditions,
        String model, String promptVersion, RunLimits limits, Instant startedAt, List<RunStep> steps, List<ToolCall> calls,
        TokenUsage usage, RunTiming timing, StopReason stopReason, RunContext context, Answer answer,
        List<ReferenceCheck> referenceChecks, Evaluation evaluation, RunError error) {
}
