package ru.vkr.rca.app.agent;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.llm.TokenEstimator;
import ru.vkr.rca.app.mcp.TelemetryMcp;

/**
 * Пошаговая диагностика через LLM + MCP — прототип S5 (docs/4.4, раздел 5).
 *
 * <p>Платформа отдаёт модели инструменты MCP-сервера как function tools, сама выполняет вызовы
 * (номера R1, R2, …) и ведёт протокол. Модель заканчивает вызовом {@code final_answer} со схемой H.
 * В прототипе агент стартует с чистого листа; сигналы доступны ему как инструмент MCP {@code get_signals}. Старт со сводки S4 — январь (решение 29).
 *
 * <p>Остановка (что раньше): {@code final_answer}; лимит шагов/токенов/времени — тогда финальный
 * запрос из запаса; «топчется» — K_stall шагов подряд та же главная гипотеза.
 */
@Component
public class StepwiseInvestigator {

    public static final String STRATEGY = "S5-proto";
    public static final String PROMPT_VERSION = "s5-proto-v1";

    private static final Logger log = LoggerFactory.getLogger(StepwiseInvestigator.class);
    private static final Pattern EMPTY = Pattern.compile("\"(lines|traces|series|edges|result)\":\\[]");
    private static final Pattern TOP =Pattern.compile("TOP:\\s*([\\w.\\-]+)\\s*/\\s*([\\w_]+)");
    private static final DateTimeFormatter RUN_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);

    static final String SYSTEM_PROMPT = """
            You are an on-call SRE assistant diagnosing an incident in a microservice application running in
            Kubernetes. You have read-only tools over the telemetry of the affected namespace.

            Goal: find the root-cause service and cause, not just where symptoms show up. Errors and latency
            propagate from callees to callers: prefer the deepest anomalous service in the call graph.

            Rules:
            - Work step by step. Before each tool call write one line:
              TOP: <service> / <cause_group> - <what you check next and why>
            - Every tool result is labelled with an id (R1, R2, ...). Cite these ids as evidence.
            - Keep queries narrow (aggregated PromQL, filtered LogQL/TraceQL): tool output is truncated.
            - Do not invent data. If a source is unavailable or empty, say so in "missing".
            - When confident, or when told to stop, call final_answer with 1-3 hypotheses, most likely first.
              cause_group is one of: %s.
            - Recommendations: 1-3 per hypothesis, kind "check" or "fix", each with evidence ids. You never execute them.
            """.formatted(String.join(", ", AnswerSchema.CAUSE_GROUPS));

    private final LlmClient llm;
    private final TelemetryMcp mcp;
    private final ProtocolStore store;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public StepwiseInvestigator(LlmClient llm, TelemetryMcp mcp, ProtocolStore store, RcaProperties props) {
        this.llm = llm;
        this.mcp = mcp;
        this.store = store;
        this.props = props;
    }

    public RunProtocol run(Incident incident) {
        return run(incident, props.limits());
    }

    public RunProtocol run(Incident incident, RcaProperties.Limits limits) {
        RunProtocol p = new RunProtocol();
        Instant started = Instant.now();
        p.runId = RUN_TS.format(started) + "-" + UUID.randomUUID().toString().substring(0, 6);
        p.incident = incident;
        p.strategy = STRATEGY;
        p.model = llm.model();
        p.promptVersion = PROMPT_VERSION;
        p.limits = limits;
        p.startedAt = started.toString();
        long t0 = System.nanoTime();
        try {
            loop(incident, limits, p, t0);
        } catch (RuntimeException e) {
            // Протокол сохраняем и при сбое: «сломанный» запуск — тоже результат эксперимента.
            p.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (p.stopReason == null) {
                p.stopReason = "error";
            }
            log.warn("run {} failed", p.runId, e);
        }
        p.timing.put("total_seconds", Math.round((System.nanoTime() - t0) / 1e7) / 100.0);
        store.saveRun(p);
        return p;
    }

    static String incidentPrompt(Incident inc) {
        String alerts = inc.alerts().stream().map(StepwiseInvestigator::describe).collect(Collectors.joining("\n"));
        return """
                Incident %s. Firing alerts:
                %s

                Analysis window W: %s .. %s (UTC).
                Baseline window B: %s .. %s.
                Find the root cause.""".formatted(inc.id(), alerts, inc.window().start(), inc.window().end(),
                inc.baseline().start(), inc.baseline().end());
    }

    private static String describe(Alert a) {
        Map<String, String> labels = new LinkedHashMap<>(a.labels());
        labels.remove("alertname");
        labels.remove("severity");
        String summary = a.annotations() == null ? "" : a.annotations().getOrDefault("summary", "");
        return "- %s severity=%s labels=%s started=%s %s".formatted(a.name(), a.severity(), labels, a.startsAt(), summary);
    }

    private void loop(Incident incident, RcaProperties.Limits L, RunProtocol p, long t0) {
        List<Map<String, Object>> tools = new ArrayList<>(mcp.openAiTools());
        tools.add(AnswerSchema.FINAL_TOOL);
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", incidentPrompt(incident)));
        Map<String, String> callTexts = new LinkedHashMap<>();
        List<String> tops = new ArrayList<>();
        List<Boolean> evidence = new ArrayList<>(); // дал ли шаг новое доказательство за главную гипотезу
        long toolsTokens = TokenEstimator.count(json.writeValueAsString(tools));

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
            Matcher m = TOP.matcher(r.content());
            String top = m.find() ? m.group(1) + "/" + m.group(2) : null;
            tops.add(top);
            evidence.add(false);

            Map<String, Object> stepRec = new LinkedHashMap<>();
            stepRec.put("step", step);
            stepRec.put("input_tokens", r.inputTokens());
            stepRec.put("estimated_input_tokens", nextCost);
            stepRec.put("output_tokens", r.outputTokens());
            stepRec.put("thought", r.content().length() > 1500 ? r.content().substring(0, 1500) : r.content());
            stepRec.put("top", top);
            List<Map<String, Object>> stepCalls = new ArrayList<>();
            stepRec.put("tool_calls", stepCalls);
            p.steps.add(stepRec);
            log.info("[{}] in={} out={} {}", step, r.inputTokens(), r.outputTokens(), oneLine(r.content()));

            messages.add(r.message());
            if (r.toolCalls().isEmpty()) {
                messages.add(Map.of("role", "user", "content", "Continue with a tool call, or call final_answer."));
                continue;
            }

            for (LlmClient.ToolCall tc : r.toolCalls()) {
                if (AnswerSchema.FINAL_TOOL_NAME.equals(tc.name())) {
                    stepCalls.add(Map.of("name", tc.name()));
                    p.stopReason = force == null ? "final_answer" : force;
                    try {
                        p.answer = json.readValue(tc.arguments(), new TypeReference<Map<String, Object>>() {
                        });
                        p.refCheck = RefChecker.check(p.answer, callTexts);
                    } catch (RuntimeException e) {
                        p.error = "broken final JSON: " + e.getMessage(); // решение 25: неудачный запуск, без повтора
                    }
                    return;
                }
                String ref = "R" + (p.calls.size() + 1);
                long c0 = System.nanoTime();
                Map<String, Object> args;
                TelemetryMcp.Result res;
                try {
                    args = tc.arguments() == null || tc.arguments().isBlank() ? Map.of()
                            : json.readValue(tc.arguments(), new TypeReference<Map<String, Object>>() {
                            });
                    res = mcp.call(tc.name(), args, incident.window().start(), incident.window().end());
                } catch (RuntimeException e) {
                    args = Map.of("raw", String.valueOf(tc.arguments()));
                    res = new TelemetryMcp.Result("tool error: " + e.getMessage(), true);
                }
                double dt = (System.nanoTime() - c0) / 1e9;
                p.addTime("tools_seconds", dt);
                callTexts.put(ref, json.writeValueAsString(args) + " " + res.text());
                if (!res.error() && top != null && RefChecker.mentions(res.text(), top.split("/")[0]) && !looksEmpty(res.text())) {
                    evidence.set(evidence.size() - 1, true);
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
                stepCalls.add(Map.of("id", ref, "name", tc.name(), "args", args, "ok", !res.error()));
                log.info("    {} {}({}) -> {} chars{}", ref, tc.name(), oneLine(json.writeValueAsString(args)),
                        res.text().length(), res.error() ? " ERROR" : "");
                messages.add(Map.of("role", "tool", "tool_call_id", tc.id(), "content", "[" + ref + "] " + res.text()));
            }
        }
        p.stopReason = "max_steps_no_answer";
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
