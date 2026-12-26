package ru.vkr.rca.app.agent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.llm.TokenEstimator;
import ru.vkr.rca.app.mcp.TelemetryMcp;
import ru.vkr.rca.app.oneshot.ContextBuilder;
import ru.vkr.rca.app.oneshot.OneShotInvestigator;
import ru.vkr.rca.app.run.DiagnosisStrategy;
import ru.vkr.rca.app.run.RunOptions;

/**
 * S5 — пошаговая диагностика через LLM + MCP (docs/4.4, раздел 5).
 *
 * <p>Старт — то же сообщение, что получает S4 (алерты, подозреваемые, рёбра, упакованные сигналы на лимит
 * C_0), но без ответа S4. Дальше модель сама запрашивает данные: платформа выполняет вызовы MCP
 * (номера R1, R2, …) и ведёт протокол. С каждым вызовом модель отдаёт текущие гипотезы H_k.
 *
 * <p>Остановка (что раньше): {@code final_answer}; лимит шагов, токенов или времени; «топчется» —
 * K_stall шагов та же главная гипотеза без новых доказательств. Кроме первого случая, платформа
 * требует итоговый ответ последним запросом из запаса.
 */
@Component
public class StepwiseInvestigator implements DiagnosisStrategy {

    public static final String PROMPT_VERSION = "s5-v1";

    private static final Logger log = LoggerFactory.getLogger(StepwiseInvestigator.class);
    private static final Pattern EMPTY = Pattern.compile("\"(lines|traces|series|edges|result|signals)\":\\[]");
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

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
            """.formatted(String.join(", ", AnswerSchema.CAUSE_GROUPS));

    private final LlmClient llm;
    private final TelemetryMcp mcp;
    private final ContextBuilder context;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public StepwiseInvestigator(LlmClient llm, TelemetryMcp mcp, ContextBuilder context, RcaProperties props) {
        this.llm = llm;
        this.mcp = mcp;
        this.context = context;
        this.props = props;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S5");
    }

    @Override
    public void diagnose(Incident incident, String id, RunOptions options, RunProtocol p) {
        RcaProperties.Limits d = props.limits();
        RcaProperties.Limits limits = new RcaProperties.Limits(options.maxSteps() == null ? d.maxSteps() : options.maxSteps(),
                options.maxInputTokens() == null ? d.maxInputTokens() : options.maxInputTokens(), d.maxTime(), d.reserveTokens(),
                d.stallSteps(), d.maxOutputTokens());
        p.model = llm.model();
        p.promptVersion = PROMPT_VERSION;
        p.limits = limits;
        long t0 = System.nanoTime();
        // C_0 — лимит однократной по умолчанию, и считается он с инструкцией S4: сообщение совпадает с S4 дословно.
        long c0 = Math.min(props.oneShot().maxInputTokens(), limits.maxInputTokens());
        ContextBuilder.Digest digest = context.pack(incident, context.rank(incident, true, options.conditions(), p),
                OneShotInvestigator.SYSTEM_PROMPT, c0, p);
        loop(incident, options, limits, digest, p, t0);
    }

    private void loop(Incident incident, RunOptions options, RcaProperties.Limits L, ContextBuilder.Digest digest, RunProtocol p, long t0) {
        List<Map<String, Object>> tools = new ArrayList<>(StepTools.withStepFields(mcp.openAiTools()));
        tools.add(AnswerSchema.FINAL_TOOL);
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", digest.user()));
        Map<String, String> refTexts = new LinkedHashMap<>(digest.refTexts());
        List<String> tops = new ArrayList<>();
        List<Boolean> evidence = new ArrayList<>(); // дал ли шаг новое доказательство за главную гипотезу
        long toolsTokens = TokenEstimator.count(json.writeValueAsString(tools));
        int refs = 0;

        for (int step = 1; step <= L.maxSteps(); step++) {
            long nextCost = TokenEstimator.count(json.writeValueAsString(messages)) + toolsTokens;
            String force = null;
            if (step == L.maxSteps()) {
                force = "max_steps";
            } else if (p.inputTokens() + nextCost + L.reserveTokens() > L.maxInputTokens()) {
                force = "token_budget";
            } else if (Duration.ofNanos(System.nanoTime() - t0).compareTo(L.maxTime()) > 0) {
                force = "time_budget";
            } else if (stalled(tops, evidence, L.stallSteps())) {
                force = "stall";
            }
            if (force != null) {
                messages.add(Map.of("role", "user", "content", "Stop investigating (" + force + "). Call final_answer now."));
            }

            LlmClient.Reply r = llm.chat(messages, tools, force == null ? "auto" : AnswerSchema.FINAL_TOOL_NAME, L.maxOutputTokens(),
                    p.runId);
            p.addUsage(r.inputTokens(), r.cachedInputTokens(), r.outputTokens());
            p.addTime("llm_seconds", r.seconds());

            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("step", step);
            rec.put("input_tokens", r.inputTokens());
            rec.put("estimated_input_tokens", nextCost);
            rec.put("output_tokens", r.outputTokens());
            if (!r.content().isBlank()) {
                rec.put("thought", r.content().length() > 1500 ? r.content().substring(0, 1500) : r.content());
            }
            p.steps.add(rec);
            messages.add(r.message());
            if (r.toolCalls().isEmpty()) {
                tops.add(null);
                evidence.add(false);
                messages.add(Map.of("role", "user", "content", "Continue with a tool call, or call final_answer."));
                continue;
            }

            // parallel_tool_calls = false: вызов в шаге один; если провайдер вернул больше — выполняем все.
            List<Map<String, Object>> stepCalls = new ArrayList<>();
            rec.put("tool_calls", stepCalls);
            String top = null;
            boolean gotEvidence = false;
            for (LlmClient.ToolCall tc : r.toolCalls()) {
                if (AnswerSchema.FINAL_TOOL_NAME.equals(tc.name())) {
                    stepCalls.add(Map.of("name", tc.name()));
                    finish(tc, force, refTexts, p);
                    return;
                }
                String ref = "R" + ++refs;
                long c0 = System.nanoTime();
                Map<String, Object> args;
                TelemetryMcp.Result res;
                try {
                    args = tc.arguments() == null || tc.arguments().isBlank() ? new LinkedHashMap<>()
                            : new LinkedHashMap<>(json.readValue(tc.arguments(), MAP));
                    List<Map<String, Object>> hyps = StepTools.takeHypotheses(args);
                    String check = StepTools.takeNextCheck(args);
                    if (!hyps.isEmpty()) {
                        rec.put("hypotheses", hyps);
                        top = hyps.getFirst().get("service") + "/" + hyps.getFirst().get("cause_group");
                    }
                    if (check != null) {
                        rec.put("next_check", check);
                    }
                    res = mcp.call(tc.name(), args, incident, options.conditions());
                } catch (RuntimeException e) {
                    args = Map.of("raw", String.valueOf(tc.arguments()));
                    res = new TelemetryMcp.Result("tool error: " + e.getMessage(), true);
                }
                double dt = (System.nanoTime() - c0) / 1e9;
                p.addTime("tools_seconds", dt);
                refTexts.put(ref, json.writeValueAsString(args) + " " + res.text());
                if (!res.error() && top != null && RefChecker.mentions(res.text(), top.split("/")[0]) && !looksEmpty(res.text())) {
                    gotEvidence = true;
                }
                Map<String, Object> call = new LinkedHashMap<>();
                call.put("id", ref);
                call.put("step", step);
                call.put("tool", tc.name());
                call.put("args", args);
                call.put("ok", !res.error());
                call.put("seconds", Math.round(dt * 1000) / 1000.0);
                call.put("chars", res.text().length());
                call.put("result", res.text());
                p.calls.add(call);
                stepCalls.add(Map.of("id", ref, "name", tc.name(), "ok", !res.error()));
                messages.add(Map.of("role", "tool", "tool_call_id", tc.id(), "content", "[" + ref + "] " + res.text()));
                log.info("[{}] {} {}({}) top={} -> {} chars{}", step, ref, tc.name(), oneLine(json.writeValueAsString(args)), top,
                        res.text().length(), res.error() ? " ERROR" : "");
            }
            tops.add(top);
            evidence.add(gotEvidence);
        }
        p.stopReason = "max_steps_no_answer";
    }

    private void finish(LlmClient.ToolCall tc, String force, Map<String, String> refTexts, RunProtocol p) {
        p.stopReason = force == null ? "final_answer" : force;
        try {
            p.answer = json.readValue(tc.arguments(), MAP);
        } catch (RuntimeException e) {
            p.error = "broken final JSON: " + e.getMessage(); // решение 25: неудачный запуск, без повтора
            return;
        }
        p.refCheck = RefChecker.check(p.answer, refTexts);
    }

    /**
     * «Топчется» (docs/4.4): K шагов подряд главная гипотеза та же и ни один из них не принёс нового
     * доказательства — непустого результата инструмента, где упомянут сервис гипотезы.
     */
    static boolean stalled(List<String> tops, List<Boolean> evidence, int k) {
        if (tops.size() < k) {
            return false;
        }
        List<String> last = tops.subList(tops.size() - k, tops.size());
        boolean sameTop = last.getFirst() != null && last.stream().allMatch(last.getFirst()::equals);
        boolean noEvidence = evidence.subList(evidence.size() - k, evidence.size()).stream().noneMatch(Boolean::booleanValue);
        return sameTop && noEvidence;
    }

    /** Пустой ответ инструмента: нет строк, трасс, рядов или рёбер. */
    static boolean looksEmpty(String text) {
        return EMPTY.matcher(text).find() || text.equals("[]");
    }

    private static String oneLine(String s) {
        String x = s.replace('\n', ' ').strip();
        return x.length() > 160 ? x.substring(0, 160) + "…" : x;
    }
}
