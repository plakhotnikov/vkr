package ru.vkr.rca.app.storage;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;

import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.evaluation.Evaluation;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RecordedConditions;
import ru.vkr.rca.app.domain.run.RunLimits;
import ru.vkr.rca.app.domain.run.RunRecord;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.StopReason;
import ru.vkr.rca.app.domain.run.TokenUsage;
import ru.vkr.rca.app.domain.run.ToolCall;
import ru.vkr.rca.app.storage.HypothesisTable.RunHypotheses;

/** Протоколы запусков: run, run_step, tool_call, evaluation и гипотезы. ER-диаграмма — docs/4.3-storage.md. */
@Repository
public class RunRepository {

    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };
    private static final TypeReference<List<StepHitRow>> STEP_HITS = new TypeReference<>() {
    };

    private final JdbcClient db;
    private final Columns columns;
    private final RowMapper mapper;
    private final HypothesisTable hypotheses;
    private final IncidentRepository incidents;

    RunRepository(JdbcClient db, Columns columns, RowMapper mapper, HypothesisTable hypotheses, IncidentRepository incidents) {
        this.db = db;
        this.columns = columns;
        this.mapper = mapper;
        this.hypotheses = hypotheses;
        this.incidents = incidents;
    }

    public void insert(RunRecord run) {
        insertRun(run);
        for (RunStep step : run.steps()) {
            db.sql("""
                    insert into run_step (run_id, step, input_tokens, output_tokens, details)
                    values (:run, :step, :input, :output, cast(:details as jsonb))""")
                    .param("run", run.runId()).param("step", step.step()).param("input", step.inputTokens()).param("output", step.outputTokens())
                    .param("details", columns.toJson(mapper.details(step))).update();
            if (step.hasHypotheses()) {
                hypotheses.insert(run.runId(), step.step(), step.hypotheses(), null);
            }
        }
        insertCalls(run);
        if (run.answer() != null) {
            hypotheses.insert(run.runId(), null, run.answer().hypotheses(), run.referenceChecks());
        }
        if (run.evaluation() != null) {
            insertEvaluation(run.runId(), run.evaluation());
        }
    }

    private void insertRun(RunRecord run) {
        db.sql("""
                insert into run (id, incident_id, strategy, series, model, prompt_version, limits, disabled_sources, topology, started_at,
                    stop_reason, error, error_code, input_tokens, cached_input_tokens, output_tokens, llm_requests, timing, context, missing)
                values (:id, :incident, :strategy, :series, :model, :prompt, cast(:limits as jsonb), :disabled, :topology, :started,
                    :stop, :error, :errorCode, :input, :cached, :output, :requests, cast(:timing as jsonb), cast(:context as jsonb), :missing)""")
                .param("id", run.runId()).param("incident", run.incident().id()).param("strategy", run.strategy())
                .param("series", Columns.text(run.series())).param("model", run.model()).param("prompt", run.promptVersion())
                .param("limits", columns.toJson(run.limits()))
                .param("disabled", Columns.texts(run.conditions().disabledSources()))
                .param("topology", run.conditions().topology())
                .param("started", Columns.time(run.startedAt())).param("stop", run.stopReason().code())
                .param("error", run.error() == null ? null : Columns.text(run.error().message()))
                .param("errorCode", run.error() == null || run.error().code() == null ? null : run.error().code().code())
                .param("input", run.usage().inputTokens()).param("cached", run.usage().cachedInputTokens())
                .param("output", run.usage().outputTokens()).param("requests", run.usage().llmRequests())
                .param("timing", columns.toJson(mapper.row(run.timing()))).param("context", columns.toJson(run.context()))
                .param("missing", run.answer() == null ? null : Columns.texts(run.answer().missing())).update();
    }

    private void insertCalls(RunRecord run) {
        int position = 1;
        for (ToolCall call : run.calls()) {
            db.sql("""
                    insert into tool_call (run_id, position, ref, step, tool, args, ok, seconds, result, details)
                    values (:run, :position, :ref, :step, :tool, cast(:args as jsonb), :ok, :seconds, :result, cast(:details as jsonb))""")
                    .param("run", run.runId()).param("position", position++).param("ref", call.id()).param("step", call.step())
                    .param("tool", Columns.text(call.tool())).param("args", columns.toJson(call.args())).param("ok", call.ok())
                    .param("seconds", call.seconds()).param("result", Columns.text(call.result()))
                    .param("details", columns.toJson(new ToolCallDetails(call.chars()))).update();
        }
    }

    private void insertEvaluation(String runId, Evaluation evaluation) {
        db.sql("""
                insert into evaluation (run_id, scenario, split, truth_services, truth_cause, hit_at_1, hit_at_3, truth_rank, cause_at_1, by_step)
                values (:run, :scenario, :split, :truth, :truthCause, :hit1, :hit3, :rank, :cause1, cast(:steps as jsonb))""")
                .param("run", runId).param("scenario", evaluation.scenario()).param("split", evaluation.split())
                .param("truth", Columns.texts(evaluation.truthServices())).param("truthCause", evaluation.truthCause())
                .param("hit1", evaluation.hitAt1()).param("hit3", evaluation.hitAt3()).param("rank", evaluation.truthRank())
                .param("cause1", evaluation.causeAt1()).param("steps", columns.toJson(mapper.rows(evaluation.byStep()))).update();
    }

    /** Протокол целиком. У гипотез итогового ответа есть id — по нему ставится оценка. */
    public Optional<RunRecord> find(String runId) {
        return db.sql("select * from run where id = :id").param("id", runId).query(RunRow::of).optional().map(this::assemble);
    }

    private RunRecord assemble(RunRow row) {
        Incident incident = incidents.find(row.incidentId())
                .orElseThrow(() -> new IllegalStateException("у запуска " + row.id() + " нет инцидента " + row.incidentId()));
        RunHypotheses found = hypotheses.read(row.id());
        Answer answer = row.missing() == null ? null : new Answer(found.answer(), row.missing());
        Evaluation evaluation = evaluation(row.id(), found.answer());
        return new RunRecord(row.id(), incident, evaluation == null ? null : evaluation.scenario(), row.strategy(), row.series(),
                new RecordedConditions(row.disabledSources(), row.topology()), row.model(), row.promptVersion(),
                columns.fromJson(row.limits(), RunLimits.class), row.startedAt(), steps(row.id(), found), calls(row.id()),
                new TokenUsage(row.inputTokens(), row.cachedInputTokens(), row.outputTokens(), row.llmRequests()),
                mapper.timing(columns.fromJson(row.timing(), TimingRow.class)), StopReason.of(row.stopReason()),
                row.context() == null ? null : new StoredContext(columns.fromJson(row.context(), JSON_OBJECT)), answer,
                answer == null ? null : hypotheses.readChecks(row.id()), evaluation, RowMapper.error(row.errorCode(), row.error()));
    }

    private List<RunStep> steps(String runId, RunHypotheses found) {
        return db.sql("select * from run_step where run_id = :run order by step").param("run", runId).query((row, n) -> {
            StepDetails details = columns.fromJson(row.getString("details"), StepDetails.class);
            int step = row.getInt("step");
            List<Hypothesis> after = found.byStep().get(step);
            return new RunStep(step, row.getLong("input_tokens"), row.getLong("output_tokens"), details.estimatedInputTokens(), details.thought(),
                    details.finishReason(), details.nextCheck(), details.toolCalls(), after);
        }).list();
    }

    private List<ToolCall> calls(String runId) {
        return db.sql("select * from tool_call where run_id = :run order by position").param("run", runId).query((row, n) -> new ToolCall(
                row.getString("ref"), row.getObject("step", Integer.class), row.getString("tool"),
                columns.fromJson(row.getString("args"), JSON_OBJECT), row.getBoolean("ok"), row.getObject("seconds", Double.class),
                columns.fromJson(row.getString("details"), ToolCallDetails.class).chars(), row.getString("result"))).list();
    }

    private Evaluation evaluation(String runId, List<Hypothesis> answer) {
        return db.sql("select * from evaluation where run_id = :run").param("run", runId).query((row, n) -> new Evaluation(
                row.getString("scenario"), row.getString("split"), Columns.texts(row, "truth_services"), row.getString("truth_cause"),
                answer.stream().map(Hypothesis::service).toList(), answer.isEmpty() ? null : answer.getFirst().causeGroup(),
                row.getBoolean("hit_at_1"), row.getBoolean("hit_at_3"), row.getObject("truth_rank", Integer.class),
                row.getObject("cause_at_1", Boolean.class), mapper.stepHits(columns.fromJson(row.getString("by_step"), STEP_HITS)))).optional()
                .orElse(null);
    }
}
