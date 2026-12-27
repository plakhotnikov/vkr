package ru.vkr.rca.app.diagnosis.stepwise;

import java.util.Set;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.DiagnosisStrategy;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.DigestPreparation;
import ru.vkr.rca.app.diagnosis.digest.PreparedDigest;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.prompt.AnswerParser;
import ru.vkr.rca.app.domain.answer.CauseGroup;
import ru.vkr.rca.app.domain.run.RunLimits;

/**
 * S5 — пошаговая диагностика через LLM + MCP (docs/4.4, раздел 5).
 *
 * <p>Старт — то же сообщение, что получает S4 (алерты, подозреваемые, рёбра, упакованные сигналы на лимит
 * C_0), но без ответа S4. Дальше модель сама запрашивает данные: платформа выполняет вызовы MCP
 * (номера R1, R2, …) и ведёт протокол. С каждым вызовом модель отдаёт текущие гипотезы H_k.
 */
@Component
public class StepwiseInvestigator implements DiagnosisStrategy {

    static final String PROMPT_VERSION = "s5-v1";

    static final String SYSTEM_PROMPT = """
            You are an on-call SRE assistant diagnosing an incident in a microservice application running in
            Kubernetes. You start from a digest prepared by rules: firing alerts, suspect services ranked by
            simple rules, call graph edges and anomaly signals [S1], [S2], ... (what differs in the incident
            window from the baseline hour before; score 1 means very anomalous). You also have read-only tools
            over the telemetry of the affected namespace to check what the digest does not show.

            Goal: find the service where the problem originates and its cause, not where symptoms show up.
            Errors and latency propagate from callees to callers: prefer the deepest anomalous service.

            Rules:
            - The rule-based ranking is only a hint and can be wrong. The culprit may have no telemetry of its
              own (database, queue, cache, network): then only its callers show symptoms.
            - Work step by step, one tool call at a time. With every call fill "hypotheses" (your current 1-3
              hypotheses, most likely first) and "next_check" (what this call checks and why).
            - Every tool result is labelled with an id (R1, R2, ...). Cite signal ids and result ids as evidence.
            - Do not repeat what the digest already says. Keep queries narrow (aggregated PromQL, filtered
              LogQL/TraceQL): tool output is truncated.
            - Do not invent data. If a source is unavailable or empty, say so in "missing".
            - As soon as the evidence is sufficient, or when told to stop, call final_answer with 1-3 hypotheses,
              most likely first. cause_group is one of: %s.
            - Recommendations: 1-3 per hypothesis, kind "check" or "fix", each with evidence ids. You never execute them.
            """.formatted(String.join(", ", CauseGroup.codes()));

    private final LlmGateway llm;
    private final TelemetryGateway telemetry;
    private final DigestPreparation digests;
    private final AnswerParser parser;
    private final RcaProperties props;
    private final JsonMapper json;

    StepwiseInvestigator(LlmGateway llm, TelemetryGateway telemetry, DigestPreparation digests, AnswerParser parser, RcaProperties props,
            JsonMapper json) {
        this.llm = llm;
        this.telemetry = telemetry;
        this.digests = digests;
        this.parser = parser;
        this.props = props;
        this.json = json;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S5");
    }

    @Override
    public DiagnosisResult diagnose(DiagnosisRequest request, RunJournal journal) {
        RcaProperties.Limits configured = props.limits();
        RunLimits limits = new RunLimits(request.options().maxStepsOr(configured.maxSteps()),
                request.options().maxInputTokensOr(configured.maxInputTokens()), configured.maxTime(), configured.reserveTokens(),
                configured.stallSteps(), configured.maxOutputTokens());
        journal.begin(llm.model(), PROMPT_VERSION, limits);
        long startedAt = System.nanoTime();
        // C_0 — лимит однократной по умолчанию: сообщение совпадает с S4 дословно.
        long digestLimit = Math.min(props.oneShot().maxInputTokens(), limits.maxInputTokens());
        PreparedDigest digest = digests.prepare(request, true, digestLimit, journal);
        return new StepwiseDialog(llm, telemetry, parser, json, request, limits, journal, startedAt).run(digest);
    }
}
