package ru.vkr.rca.app.oneshot;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.AnswerSchema;
import ru.vkr.rca.app.agent.ProtocolStore;
import ru.vkr.rca.app.agent.RefChecker;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.llm.TokenEstimator;
import ru.vkr.rca.app.mcp.TelemetryMcp;

/**
 * Однократная диагностика (docs/4.4, схема S4): данные через MCP → сигналы → подозреваемые →
 * упаковка в лимит → один запрос к LLM с JSON по схеме H → проверка ссылок → протокол.
 *
 * <ul>
 * <li>S1 — только правила: топ-3 подозреваемых = ответ, без LLM, без причины и рекомендаций;</li>
 * <li>S3 — однократная без графа: подозреваемые по странности;</li>
 * <li>S4 — однократная с графом: «самый глубокий странный».</li>
 * </ul>
 */
@Component
public class OneShotInvestigator {

    public static final String PROMPT_VERSION = "oneshot-v1";
    public static final Set<String> STRATEGIES = Set.of("S1", "S3", "S4");

    private static final Logger log = LoggerFactory.getLogger(OneShotInvestigator.class);
    private static final DateTimeFormatter RUN_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);
    /** Метки алерта, где может стоять имя сервиса (KafkaConsumerLag — group, рестарты — контейнер). */
    static final List<String> ALERT_SERVICE_LABELS = List.of("service_name", "service", "group", "k8s_deployment_name",
            "k8s_container_name", "container", "job");

    static final String SYSTEM_PROMPT = """
            You are an on-call SRE assistant diagnosing an incident in a microservice application running in
            Kubernetes. You get the firing alerts, suspect services ranked by simple rules, call graph edges
            between candidate services (when available) and anomaly signals selected from metrics, logs,
            traces and Kubernetes events: what differs in the incident window from the baseline hour before.
            Signals are labelled [S1], [S2], ...; score 1 means very anomalous.

            Task: answer with 1-3 root-cause hypotheses, most likely first (JSON by the given schema).
            - The root cause is the service where the problem originates, not where symptoms show up.
              Errors and latency propagate from callees to callers: prefer the deepest anomalous service.
            - The rule-based ranking is only a hint and can be wrong.
            - Cite signal ids as evidence. Do not invent ids, services or data.
            - cause_group is one of: %s.
            - Recommendations: 1-3 per hypothesis, kind "check" or "fix", each with evidence ids. You never execute them.
            - In "missing" list data you lacked to be sure.
            """.formatted(String.join(", ", AnswerSchema.CAUSE_GROUPS));

    private final LlmClient llm;
    private final TelemetryMcp mcp;
    private final ProtocolStore store;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public OneShotInvestigator(LlmClient llm, TelemetryMcp mcp, ProtocolStore store, RcaProperties props) {
        this.llm = llm;
        this.mcp = mcp;
        this.store = store;
        this.props = props;
    }

    /** Собранные через MCP данные инцидента: сигналы, граф, состояние источников. */
    public record Collected(List<SignalItem> signals, CallGraph graph, Map<String, Object> sources, List<Map<String, Object>> calls) {
    }

    /**
     * @param strategy S1 | S3 | S4
     * @param maxInputTokens C_max; null — из конфигурации
     */
    public RunProtocol run(Incident incident, String strategy, Long maxInputTokens) {
        RcaProperties.OneShot cfg = props.oneShot();
        long cMax = maxInputTokens == null ? cfg.maxInputTokens() : maxInputTokens;
        RunProtocol p = new RunProtocol();
        Instant started = Instant.now();
        p.runId = RUN_TS.format(started) + "-" + strategy.toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID().toString().substring(0, 6);
        p.incident = incident;
        p.strategy = strategy;
        p.model = "S1".equals(strategy) ? null : llm.model();
        p.promptVersion = "S1".equals(strategy) ? null : PROMPT_VERSION;
        p.limits = new RcaProperties.Limits(1, cMax, props.limits().maxTime(), 0, 0, cfg.maxOutputTokens());
        p.startedAt = started.toString();
        p.context = new LinkedHashMap<>();
        long t0 = System.nanoTime();
        try {
            body(incident, strategy, cMax, p);
        } catch (RuntimeException e) {
            p.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            p.stopReason = "error";
            log.warn("run {} failed", p.runId, e);
        }
        p.timing.put("total_seconds", Math.round((System.nanoTime() - t0) / 1e7) / 100.0);
        store.saveRun(p);
        return p;
    }

    private void body(Incident incident, String strategy, long cMax, RunProtocol p) {
        RcaProperties.OneShot cfg = props.oneShot();
        boolean useGraph = !"S3".equals(strategy);
        long c0 = System.nanoTime();
        Collected data = collect(incident, useGraph);
        p.addTime("tools_seconds", (System.nanoTime() - c0) / 1e9);
        p.calls.addAll(data.calls());

        Set<String> va = alertServices(incident);
        SuspectRanker.Params rp = new SuspectRanker.Params(cfg.dDown(), cfg.dUp(), cfg.gamma(), cfg.delta(), cfg.topK(),
                cfg.noGraphThreshold(), cfg.k8sStrong());
        SuspectRanker.Ranking ranking = SuspectRanker.rank(va, data.signals(), data.graph(), useGraph, rp);
        p.context.put("alert_services", va);
        p.context.put("signals_total", data.signals().size());
        p.context.put("sources", data.sources());
        p.context.put("graph_edges", data.graph().edges().size());
        p.context.put("ranking_note", ranking.note());
        p.context.put("candidates", ranking.candidates().size());
        p.context.put("suspects", ranking.suspects());
        p.context.put("settings", cfg);

        if ("S1".equals(strategy)) {
            p.answer = rulesAnswer(ranking);
            p.stopReason = "rules";
            return;
        }

        // Обязательная часть C_fixed: инструкция, формат ответа (схема), алерты, подозреваемые, рёбра.
        String header = header(incident, ranking, data, useGraph);
        // Формат ответа — JSON-схема H в response_format: считаем её в обязательную часть.
        long toolsTokens = TokenEstimator.count(json.writeValueAsString(AnswerSchema.ANSWER));
        long fixed = TokenEstimator.count(json.writeValueAsString(messages(header, ""))) + toolsTokens;
        long budget = cMax - fixed;
        p.context.put("fixed_tokens", fixed);
        if (budget <= 0) {
            throw new IllegalStateException("C_max=%d меньше обязательной части %d".formatted(cMax, fixed));
        }
        List<String> order = ranking.suspects().stream().map(SuspectRanker.Suspect::service).toList();
        ContextPacker.Packed packed = ContextPacker.pack(data.signals(), order, budget, TokenEstimator::count);
        List<Map<String, Object>> messages = messages(header, packed.text());
        long estimated = TokenEstimator.count(json.writeValueAsString(messages)) + toolsTokens;
        // Экранирование JSON добавляет к весу строк немного токенов: ужимаем бюджет, пока запрос не влезет.
        for (int i = 0; i < 5 && estimated > cMax; i++) {
            budget -= (estimated - cMax) + 10;
            packed = ContextPacker.pack(data.signals(), order, budget, TokenEstimator::count);
            messages = messages(header, packed.text());
            estimated = TokenEstimator.count(json.writeValueAsString(messages)) + toolsTokens;
        }
        p.context.put("signal_budget", budget);
        p.context.put("signals_packed", packed.lines().size());
        p.context.put("signals_packed_guaranteed", packed.lines().stream().filter(ContextPacker.Line::guaranteed).count());
        p.context.put("signal_tokens", packed.tokens());
        p.context.put("estimated_input_tokens", estimated);
        p.context.put("suspects_without_signal", packed.suspectsWithoutSignal());
        p.context.put("prompt", messages.get(1).get("content"));

        LlmClient.Reply r = llm.structured(messages, "rca_answer", AnswerSchema.ANSWER, p.limits.maxOutputTokens(), p.runId);
        p.addUsage(r.inputTokens(), r.cachedInputTokens(), r.outputTokens());
        p.addTime("llm_seconds", r.seconds());
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("step", 1);
        step.put("input_tokens", r.inputTokens());
        step.put("estimated_input_tokens", estimated);
        step.put("output_tokens", r.outputTokens());
        step.put("finish_reason", r.finishReason());
        p.steps.add(step);
        if (r.content() == null || r.content().isBlank()) {
            p.stopReason = "no_answer";
            p.error = "пустой ответ LLM (finish_reason=" + r.finishReason() + ")";
            return;
        }
        p.stopReason = "final_answer";
        try {
            p.answer = json.readValue(r.content(), new TypeReference<Map<String, Object>>() {
            });
        } catch (RuntimeException e) {
            p.error = "broken final JSON: " + e.getMessage(); // решение 25: неудачный запуск, без повтора
            return;
        }
        p.refCheck = RefChecker.check(p.answer, packed.refTexts());
        log.info("run {} {}: in={} out={} signals {}/{} top={}", p.runId, strategy, r.inputTokens(), r.outputTokens(),
                packed.lines().size(), data.signals().size(), topService(p.answer));
    }

    static List<Map<String, Object>> messages(String header, String signals) {
        String user = header + "\nSignals (anomalies vs baseline; cite ids as evidence):\n" + (signals.isBlank() ? "(none)\n" : signals);
        return List.of(Map.of("role", "system", "content", SYSTEM_PROMPT), Map.of("role", "user", "content", user));
    }

    /** Сбор данных через MCP-сервер: сигналы за W и B, граф сервисов за B и W. */
    public Collected collect(Incident inc, boolean withGraph) {
        Instant ws = inc.window().start(), we = inc.window().end(), bs = inc.baseline().start(), be = inc.baseline().end();
        List<Map<String, Object>> calls = new ArrayList<>();
        Map<String, Object> raw = timed(calls, "get_signals", Map.of(), () -> mcp.callRaw("get_signals", Map.of(), ws, we, bs));
        List<SignalItem> signals = new ArrayList<>();
        for (Object o : (List<?>) raw.getOrDefault("signals", List.of())) {
            Map<?, ?> m = (Map<?, ?>) o;
            @SuppressWarnings("unchecked")
            Map<String, Object> details = m.get("details") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
            signals.add(new SignalItem(String.valueOf(m.get("service")), String.valueOf(m.get("type")),
                    ((Number) m.get("score")).doubleValue(), String.valueOf(m.get("summary")), String.valueOf(m.get("source")), details));
        }
        signals.removeIf(s -> props.oneShot().ignoreServices().contains(s.service()));
        @SuppressWarnings("unchecked")
        Map<String, Object> sources = new LinkedHashMap<>((Map<String, Object>) raw.getOrDefault("sources", Map.of()));
        CallGraph graph = CallGraph.EMPTY;
        if (withGraph) {
            try {
                Map<String, Object> argsB = Map.of("start", bs.toString(), "end", be.toString());
                Map<String, Object> argsW = Map.of("start", ws.toString(), "end", we.toString());
                List<CallGraph.RawEdge> b = edges(timed(calls, "service_graph", argsB, () -> mcp.callRaw("service_graph", argsB, ws, we, bs)));
                List<CallGraph.RawEdge> w = edges(timed(calls, "service_graph", argsW, () -> mcp.callRaw("service_graph", argsW, ws, we, bs)));
                graph = CallGraph.of(b, w, props.oneShot().aliases(), props.oneShot().ignoreServices());
                sources.put("service_graph", Map.of("ok", true, "edges", graph.edges().size()));
            } catch (RuntimeException e) {
                // п. 4.7: нет графа — работаем как без графа, пишем в протокол.
                sources.put("service_graph", Map.of("ok", false, "error", String.valueOf(e.getMessage())));
            }
        }
        return new Collected(signals, graph, sources, calls);
    }

    private Map<String, Object> timed(List<Map<String, Object>> calls, String tool, Map<String, Object> args,
            java.util.function.Supplier<TelemetryMcp.Result> body) {
        long t0 = System.nanoTime();
        TelemetryMcp.Result r = body.get();
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("id", "D" + (calls.size() + 1));
        c.put("tool", tool);
        c.put("args", args);
        c.put("ok", !r.error());
        c.put("seconds", Math.round((System.nanoTime() - t0) / 1e6) / 1000.0);
        c.put("chars", r.text().length());
        calls.add(c);
        if (r.error()) {
            throw new IllegalStateException(tool + ": " + r.text());
        }
        return json.readValue(r.text(), new TypeReference<Map<String, Object>>() {
        });
    }

    private static List<CallGraph.RawEdge> edges(Map<String, Object> raw) {
        List<CallGraph.RawEdge> out = new ArrayList<>();
        for (Object o : (List<?>) raw.getOrDefault("edges", List.of())) {
            Map<?, ?> m = (Map<?, ?>) o;
            out.add(new CallGraph.RawEdge(String.valueOf(m.get("client")), String.valueOf(m.get("server")), String.valueOf(m.get("type")),
                    ((Number) m.get("requests")).doubleValue(), ((Number) m.get("failed")).doubleValue()));
        }
        return out;
    }

    public static Set<String> alertServices(Incident inc) {
        Set<String> out = new LinkedHashSet<>();
        for (Alert a : inc.alerts()) {
            ALERT_SERVICE_LABELS.stream().map(a.labels()::get).filter(v -> v != null && !v.isBlank()).findFirst().ifPresent(out::add);
        }
        return out;
    }

    String header(Incident inc, SuspectRanker.Ranking ranking, Collected data, boolean useGraph) {
        StringBuilder sb = new StringBuilder();
        sb.append("Incident ").append(inc.id()).append(". Firing alerts:\n");
        for (Alert a : inc.alerts()) {
            Map<String, String> labels = new LinkedHashMap<>(a.labels());
            labels.remove("alertname");
            labels.remove("severity");
            String summary = a.annotations() == null ? "" : a.annotations().getOrDefault("summary", "");
            sb.append("- %s severity=%s labels=%s started=%s %s\n".formatted(a.name(), a.severity(), labels, a.startsAt(), summary));
        }
        sb.append("Analysis window W: %s .. %s (UTC). Baseline B: %s .. %s.\n".formatted(inc.window().start(), inc.window().end(),
                inc.baseline().start(), inc.baseline().end()));
        List<String> down = new ArrayList<>();
        data.sources().forEach((k, v) -> {
            if (v instanceof Map<?, ?> m && Boolean.FALSE.equals(m.get("ok"))) {
                down.add(k + " (" + m.get("error") + ")");
            }
        });
        if (!down.isEmpty()) {
            sb.append("Unavailable data sources: ").append(String.join("; ", down)).append('\n');
        }
        sb.append('\n').append(useGraph && ranking.usedGraph()
                ? "Suspects ranked by rules (deepest anomalous service along the call graph; anomaly = max signal score):\n"
                : "Suspects ranked by rules (by anomaly = max signal score; no call graph):\n");
        int i = 0;
        for (SuspectRanker.Suspect s : ranking.suspects()) {
            sb.append(String.format(Locale.ROOT, "%d. %s rank=%.2f anomaly=%.2f%s%s%s\n", ++i, s.service(), s.rank(), s.anomaly(),
                    s.alerted() ? " alerted" : "", s.k8s() ? " k8s_event" : "",
                    s.worstCallee() != null ? String.format(Locale.ROOT, " worst_callee=%s(%.2f)", s.worstCallee(), s.worstCalleeAnomaly()) : ""));
        }
        if (ranking.suspects().isEmpty()) {
            sb.append("(none: no anomalous services found)\n");
        }
        if (useGraph && !data.graph().isEmpty()) {
            double bMin = Math.max(1, Duration.between(inc.baseline().start(), inc.baseline().end()).toSeconds() / 60.0);
            double wMin = Math.max(1, Duration.between(inc.window().start(), inc.window().end()).toSeconds() / 60.0);
            List<CallGraph.EdgeStat> edges = new ArrayList<>(data.graph().among(ranking.candidates()));
            edges.sort((x, y) -> Double.compare(Math.abs(y.failRatioW() - y.failRatioB()), Math.abs(x.failRatioW() - x.failRatioB())));
            if (!edges.isEmpty()) {
                sb.append("\nCall graph edges among candidates (client -> server: calls/min and failed share, baseline B -> window W):\n");
                for (CallGraph.EdgeStat e : edges.subList(0, Math.min(props.oneShot().edgeLimit(), edges.size()))) {
                    sb.append(String.format(Locale.ROOT, "%s -> %s%s: %.1f/min %s -> %.1f/min %s\n", e.client(), e.server(),
                            "messaging_system".equals(e.type()) ? " (async)" : "", e.reqB() / bMin, pct(e.failRatioB()),
                            e.reqW() / wMin, pct(e.failRatioW())));
                }
            }
        }
        return sb.toString();
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, v > 0 && v < 0.01 ? "%.1f%% failed" : "%.0f%% failed", v * 100);
    }

    /** S1: топ-3 подозреваемых — три гипотезы, без причины и рекомендаций. */
    static Map<String, Object> rulesAnswer(SuspectRanker.Ranking ranking) {
        List<Map<String, Object>> hyps = new ArrayList<>();
        for (SuspectRanker.Suspect s : ranking.suspects().subList(0, Math.min(3, ranking.suspects().size()))) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("service", s.service());
            h.put("cause_group", null);
            h.put("explanation", String.format(Locale.ROOT, "rule-based rank=%.2f anomaly=%.2f", s.rank(), s.anomaly()));
            h.put("evidence", List.of());
            h.put("recommendations", List.of());
            hyps.add(h);
        }
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("hypotheses", hyps);
        a.put("missing", List.of());
        return a;
    }

    @SuppressWarnings("unchecked")
    static String topService(Map<String, Object> answer) {
        List<Map<String, Object>> h = (List<Map<String, Object>>) answer.getOrDefault("hypotheses", List.of());
        return h.isEmpty() ? null : String.valueOf(h.getFirst().get("service"));
    }
}
