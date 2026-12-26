package ru.vkr.rca.app.oneshot;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.AnswerSchema;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.TokenEstimator;
import ru.vkr.rca.app.mcp.TelemetryMcp;
import ru.vkr.rca.app.run.RunConditions;

/**
 * Подготовка данных инцидента (docs/4.4, разделы 1–2): сигналы и граф через MCP → подозреваемые →
 * упаковка в лимит. Общая часть S1, S3, S4 и старта S5: пошаговая начинает с того же сообщения,
 * что S4, поэтому разница между ними — польза шагов (решение 29).
 */
@Component
public class ContextBuilder {

    /** Метки алерта, где может стоять имя сервиса (KafkaConsumerLag — group, рестарты — контейнер). */
    static final List<String> ALERT_SERVICE_LABELS = List.of("service_name", "service", "group", "k8s_deployment_name",
            "k8s_container_name", "container", "job");

    private final TelemetryMcp mcp;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public ContextBuilder(TelemetryMcp mcp, RcaProperties props) {
        this.mcp = mcp;
        this.props = props;
    }

    /** Собранные через MCP данные инцидента: сигналы, граф, состояние источников. */
    public record Collected(List<SignalItem> signals, CallGraph graph, Map<String, Object> sources, List<Map<String, Object>> calls) {
    }

    /** Данные и подозреваемые. */
    public record Ranked(Collected data, SuspectRanker.Ranking ranking, boolean useGraph) {
    }

    /**
     * Готовый запрос.
     *
     * @param user сообщение пользователя: алерты, подозреваемые, рёбра, сигналы
     * @param refTexts номер сигнала → строка: для проверки ссылок
     * @param estimatedTokens оценка всего однократного запроса
     */
    public record Digest(String user, Map<String, String> refTexts, long estimatedTokens) {
    }

    /** Сбор и отбор подозреваемых; ход записывается в протокол. */
    public Ranked rank(Incident incident, boolean useGraph, RunConditions conditions, RunProtocol p) {
        RcaProperties.OneShot cfg = props.oneShot();
        long c0 = System.nanoTime();
        Collected data = collect(incident, useGraph, conditions);
        p.addTime("tools_seconds", (System.nanoTime() - c0) / 1e9);
        p.calls.addAll(data.calls());
        Set<String> va = alertServices(incident);
        SuspectRanker.Params rp = new SuspectRanker.Params(cfg.dDown(), cfg.dUp(), cfg.gamma(), cfg.delta(), cfg.topK(),
                cfg.noGraphThreshold(), cfg.k8sStrong());
        SuspectRanker.Ranking ranking = SuspectRanker.rank(va, data.signals(), data.graph(), useGraph, rp);
        p.context = p.context == null ? new LinkedHashMap<>() : p.context;
        p.context.put("alert_services", va);
        p.context.put("signals_total", data.signals().size());
        p.context.put("sources", data.sources());
        p.context.put("graph_edges", data.graph().edges().size());
        p.context.put("ranking_note", ranking.note());
        p.context.put("candidates", ranking.candidates().size());
        p.context.put("suspects", ranking.suspects());
        p.context.put("settings", cfg);
        return new Ranked(data, ranking, useGraph);
    }

    /**
     * Упаковка в лимит однократного запроса C_max. Обязательная часть C_fixed: инструкция, формат
     * ответа (схема H), алерты, подозреваемые, рёбра.
     */
    public Digest pack(Incident incident, Ranked r, String systemPrompt, long cMax, RunProtocol p) {
        String header = header(incident, r.ranking(), r.data(), r.useGraph());
        // Формат ответа — JSON-схема H в response_format: считаем её в обязательную часть.
        long schema = TokenEstimator.count(json.writeValueAsString(AnswerSchema.ANSWER));
        long fixed = estimate(systemPrompt, user(header, "")) + schema;
        long budget = cMax - fixed;
        p.context.put("fixed_tokens", fixed);
        if (budget <= 0) {
            throw new IllegalStateException("C_max=%d меньше обязательной части %d".formatted(cMax, fixed));
        }
        List<String> order = r.ranking().suspects().stream().map(SuspectRanker.Suspect::service).toList();
        ContextPacker.Packed packed = ContextPacker.pack(r.data().signals(), order, budget, TokenEstimator::count);
        String user = user(header, packed.text());
        long estimated = estimate(systemPrompt, user) + schema;
        // Экранирование JSON добавляет к весу строк немного токенов: ужимаем бюджет, пока запрос не влезет.
        for (int i = 0; i < 5 && estimated > cMax; i++) {
            budget -= (estimated - cMax) + 10;
            packed = ContextPacker.pack(r.data().signals(), order, budget, TokenEstimator::count);
            user = user(header, packed.text());
            estimated = estimate(systemPrompt, user) + schema;
        }
        p.context.put("signal_budget", budget);
        p.context.put("signals_packed", packed.lines().size());
        p.context.put("signals_packed_guaranteed", packed.lines().stream().filter(ContextPacker.Line::guaranteed).count());
        p.context.put("signal_tokens", packed.tokens());
        p.context.put("estimated_input_tokens", estimated);
        p.context.put("suspects_without_signal", packed.suspectsWithoutSignal());
        p.context.put("prompt", user);
        return new Digest(user, packed.refTexts(), estimated);
    }

    static List<Map<String, Object>> messages(String systemPrompt, String user) {
        return List.of(Map.of("role", "system", "content", systemPrompt), Map.of("role", "user", "content", user));
    }

    long estimate(String systemPrompt, String user) {
        return TokenEstimator.count(json.writeValueAsString(messages(systemPrompt, user)));
    }

    static String user(String header, String signals) {
        return header + "\nSignals (anomalies vs baseline; cite ids as evidence):\n" + (signals.isBlank() ? "(none)\n" : signals);
    }

    /** Общее начало запроса S2–S5: алерты, окна, недоступные источники. */
    static String incidentHeader(Incident inc, Map<String, Object> sources) {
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
        sources.forEach((k, v) -> {
            if (v instanceof Map<?, ?> m && Boolean.FALSE.equals(m.get("ok"))) {
                down.add(k + " (" + m.get("error") + ")");
            }
        });
        if (!down.isEmpty()) {
            sb.append("Unavailable data sources: ").append(String.join("; ", down)).append('\n');
        }
        return sb.toString();
    }

    /** Сбор данных через MCP-сервер: сигналы за W и B, граф сервисов за B и W. */
    public Collected collect(Incident inc, boolean withGraph, RunConditions conditions) {
        Instant ws = inc.window().start(), we = inc.window().end(), bs = inc.baseline().start(), be = inc.baseline().end();
        List<Map<String, Object>> calls = new ArrayList<>();
        Map<String, Object> raw = timed(calls, "get_signals", Map.of(), () -> mcp.callRaw("get_signals", Map.of(), inc, conditions));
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
                List<CallGraph.RawEdge> b = edges(timed(calls, "service_graph", argsB, () -> mcp.callRaw("service_graph", argsB, inc, conditions)));
                List<CallGraph.RawEdge> w = edges(timed(calls, "service_graph", argsW, () -> mcp.callRaw("service_graph", argsW, inc, conditions)));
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
            boolean declared = Boolean.TRUE.equals(m.get("declared"));
            out.add(new CallGraph.RawEdge(String.valueOf(m.get("client")), String.valueOf(m.get("server")), String.valueOf(m.get("type")),
                    declared ? 0 : ((Number) m.get("requests")).doubleValue(), declared ? 0 : ((Number) m.get("failed")).doubleValue(), declared));
        }
        return out;
    }

    public static Set<String> alertServices(Incident inc) {
        Set<String> out = new LinkedHashSet<>();
        inc.alerts().forEach(a -> alertService(a).ifPresent(out::add));
        return out;
    }

    /** Сервис, на который указывает алерт. */
    public static java.util.Optional<String> alertService(Alert a) {
        return ALERT_SERVICE_LABELS.stream().map(a.labels()::get).filter(v -> v != null && !v.isBlank()).findFirst();
    }

    String header(Incident inc, SuspectRanker.Ranking ranking, Collected data, boolean useGraph) {
        StringBuilder sb = new StringBuilder(incidentHeader(inc, data.sources()));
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
                    if (e.declared()) {
                        sb.append("%s -> %s%s: declared by hand, no call statistics\n".formatted(e.client(), e.server(),
                                "messaging_system".equals(e.type()) ? " (async)" : ""));
                        continue;
                    }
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
}
