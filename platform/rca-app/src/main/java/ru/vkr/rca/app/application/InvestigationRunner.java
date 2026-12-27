package ru.vkr.rca.app.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import ru.vkr.rca.app.application.StrategyRegistry.NamedStrategy;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.evaluation.Evaluation;
import ru.vkr.rca.app.domain.evaluation.Evaluator;
import ru.vkr.rca.app.domain.evaluation.ScenarioCard;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RecordedConditions;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.RunOptions;
import ru.vkr.rca.app.domain.run.RunRecord;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.StopReason;

/**
 * Один запуск стратегии: журнал, оценка по карточке, сохранение. Сбой стратегии — тоже результат
 * эксперимента: протокол с причиной сохраняется. Транзакция открывается только на сохранение —
 * запросы к LLM и MCP идут вне её.
 */
@Service
class InvestigationRunner {

    private static final Logger log = LoggerFactory.getLogger(InvestigationRunner.class);

    /** Проверенный запуск. @param card null — без оценки */
    record Plan(NamedStrategy strategy, RunOptions options, ScenarioCard card, String series) {
    }

    private final RunService runs;
    private final IdGenerator ids;
    private final Clock clock;

    InvestigationRunner(RunService runs, IdGenerator ids, Clock clock) {
        this.runs = runs;
        this.ids = ids;
        this.clock = clock;
    }

    RunRecord run(Incident incident, Plan plan) {
        String runId = ids.run(plan.strategy().id());
        try (MDC.MDCCloseable incidentTag = LogContext.incident(incident.id()); MDC.MDCCloseable runTag = LogContext.run(runId)) {
            Instant startedAt = Instant.now(clock);
            long started = System.nanoTime();
            RunJournal journal = new RunJournal();
            DiagnosisResult result = diagnose(new DiagnosisRequest(runId, plan.strategy().id(), incident, plan.options()), plan, journal);
            RunRecord run = record(runId, incident, plan, startedAt, journal, result, (System.nanoTime() - started) / 1e9);
            runs.save(run);
            log.info("{}: остановка {}, вход {} токенов, запросов {}, ошибка {}", run.strategy(), run.stopReason().code(),
                    run.usage().inputTokens(), run.usage().llmRequests(), run.error() == null ? "нет" : run.error().code().code());
            return run;
        }
    }

    private static DiagnosisResult diagnose(DiagnosisRequest request, Plan plan, RunJournal journal) {
        try {
            return plan.strategy().implementation().diagnose(request, journal);
        } catch (DiagnosisException e) {
            log.warn("запуск не удался: {}", e.getMessage(), e.getCause());
            return DiagnosisResult.failed(StopReason.ERROR, e.code(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("запуск не удался: непредвиденная ошибка", e);
            return DiagnosisResult.failed(StopReason.ERROR, RunErrorCode.INTERNAL, "внутренняя ошибка (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static RunRecord record(String runId, Incident incident, Plan plan, Instant startedAt, RunJournal journal, DiagnosisResult result,
            double elapsedSeconds) {
        Evaluation evaluation = plan.card() == null ? null : Evaluator.evaluate(plan.card(), result.answer(), hypothesesByStep(journal.steps()));
        return new RunRecord(runId, incident, plan.card() == null ? null : plan.card().id(), plan.strategy().id(), plan.series(),
                RecordedConditions.of(plan.options().conditions()), journal.model(), journal.promptVersion(), journal.limits(), startedAt, journal.steps(),
                journal.calls(), journal.usage(), journal.timing(elapsedSeconds), result.stopReason(), journal.context(), result.answer(),
                result.referenceChecks(), evaluation, result.error());
    }

    private static SortedMap<Integer, List<Hypothesis>> hypothesesByStep(List<RunStep> steps) {
        SortedMap<Integer, List<Hypothesis>> byStep = new TreeMap<>();
        steps.stream().filter(RunStep::hasHypotheses).forEach(s -> byStep.put(s.step(), s.hypotheses()));
        return byStep;
    }
}
