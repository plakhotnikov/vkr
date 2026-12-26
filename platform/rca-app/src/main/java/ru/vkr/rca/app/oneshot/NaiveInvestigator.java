package ru.vkr.rca.app.oneshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.AnswerSchema;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.llm.TokenEstimator;
import ru.vkr.rca.app.mcp.TelemetryMcp;
import ru.vkr.rca.app.run.DiagnosisStrategy;
import ru.vkr.rca.app.run.RunOptions;

/**
 * S2 — однократная «в лоб»: алерт, сырые ряды метрик и последние строки логов окна W, обрезка по
 * лимиту, один запрос к LLM. Ни нормы B, ни сигналов, ни подозреваемых, ни графа: разница S2 → S3
 * показывает пользу фильтрации.
 *
 * <p>Обрезка простая: метрики по порядку конфигурации — не больше своей доли лимита, логи — от новых
 * к старым, пока влезают.
 */
@Component
public class NaiveInvestigator implements DiagnosisStrategy {

    public static final String PROMPT_VERSION = "naive-v1";

    /** Задание и правила — как у S3/S4 (docs/4.4, раздел 3), отличается только описание входа. */
    static final String SYSTEM_PROMPT = """
            You are an on-call SRE assistant diagnosing an incident in a microservice application running in
            Kubernetes. You get the firing alerts and raw telemetry of the incident window: metric time series
            per service and the latest log lines. The data is truncated to fit the limit.
            Data items are labelled [S1], [S2], ...

            Task: answer with 1-3 root-cause hypotheses, most likely first (JSON by the given schema).
            - The root cause is the service where the problem originates, not where symptoms show up.
              Errors and latency propagate from callees to callers: prefer the deepest anomalous service.
            - Cite item ids as evidence. Do not invent ids, services or data.
            - cause_group is one of: %s.
            - Recommendations: 1-3 per hypothesis, kind "check" or "fix", each with evidence ids. You never execute them.
            - In "missing" list data you lacked to be sure.
            """.formatted(String.join(", ", AnswerSchema.CAUSE_GROUPS));

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final LlmClient llm;
    private final TelemetryMcp mcp;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public NaiveInvestigator(LlmClient llm, TelemetryMcp mcp, RcaProperties props) {
        this.llm = llm;
        this.mcp = mcp;
        this.props = props;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S2");
    }

    @Override
    public void diagnose(Incident incident, String id, RunOptions options, RunProtocol p) {
        RcaProperties.Naive cfg = props.naive();
        long cMax = options.maxInputTokens() == null ? props.oneShot().maxInputTokens() : options.maxInputTokens();
        p.model = llm.model();
        p.promptVersion = PROMPT_VERSION;
        p.limits = new RcaProperties.Limits(1, cMax, props.limits().maxTime(), 0, 0, props.oneShot().maxOutputTokens());

        Map<String, Object> sources = new LinkedHashMap<>();
        long c0 = System.nanoTime();
        List<String> metrics = metricLines(incident, options, p, sources);
        List<String> logs = logLines(incident, options, p, sources);
        p.addTime("tools_seconds", (System.nanoTime() - c0) / 1e9);

        String header = ContextBuilder.incidentHeader(incident, sources);
        long fixed = tokens(header, "") + TokenEstimator.count(json.writeValueAsString(AnswerSchema.ANSWER));
        if (fixed >= cMax) {
            throw new IllegalStateException("C_max=%d меньше обязательной части %d".formatted(cMax, fixed));
        }
        Cut cut = cut(metrics, logs, cMax - fixed, cfg.metricsShare());
        String user = user(header, cut.text());
        p.context = new LinkedHashMap<>();
        p.context.put("sources", sources);
        p.context.put("fixed_tokens", fixed);
        p.context.put("metric_series", metrics.size());
        p.context.put("metric_series_packed", cut.metrics());
        p.context.put("log_lines", logs.size());
        p.context.put("log_lines_packed", cut.logs());
        p.context.put("prompt", user);
        p.context.put("settings", cfg);
        long estimated = fixed + cut.tokens();
        p.context.put("estimated_input_tokens", estimated);
        SingleAnswer.ask(llm, ContextBuilder.messages(SYSTEM_PROMPT, user), estimated, cut.refTexts(), p);
    }

    private long tokens(String header, String data) {
        return TokenEstimator.count(json.writeValueAsString(ContextBuilder.messages(SYSTEM_PROMPT, user(header, data))));
    }

    static String user(String header, String data) {
        return header + "\nRaw telemetry of the window W (cite ids as evidence):\n" + (data.isBlank() ? "(none)\n" : data);
    }

    /** Что вошло в лимит. */
    record Cut(String text, Map<String, String> refTexts, long tokens, int metrics, int logs) {
    }

    static Cut cut(List<String> metrics, List<String> logs, long budget, double metricsShare) {
        Map<String, String> refs = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        long used = 0;
        int[] taken = new int[2];
        for (int part = 0; part < 2; part++) {
            long limit = part == 0 ? (long) (budget * metricsShare) : budget;
            for (String line : part == 0 ? metrics : logs) {
                String id = "S" + (refs.size() + 1);
                String row = "[" + id + "] " + line;
                // Вес — строка внутри JSON: с экранированием кавычек и перевода строки.
                long w = TokenEstimator.count(JsonMapper.shared().writeValueAsString(row + "\n"));
                if (used + w > limit) {
                    break; // «в лоб»: не влезло — остальное отбрасываем
                }
                used += w;
                refs.put(id, row);
                text.append(row).append('\n');
                taken[part]++;
            }
        }
        return new Cut(text.toString(), refs, used, taken[0], taken[1]);
    }

    private List<String> metricLines(Incident inc, RunOptions options, RunProtocol p, Map<String, Object> sources) {
        List<String> out = new ArrayList<>();
        int failed = 0;
        String error = null;
        for (RcaProperties.RawMetric m : props.naive().metrics()) {
            Map<String, Object> r = call(p, "query_metrics", Map.of("promql", m.query(), "step", props.naive().step()), inc, options);
            if (r.containsKey("error")) {
                failed++;
                error = String.valueOf(r.get("error"));
                continue;
            }
            Map<String, String> lines = new TreeMap<>();
            for (Object o : (List<?>) r.getOrDefault("series", List.of())) {
                Map<?, ?> s = (Map<?, ?>) o;
                Map<?, ?> labels = (Map<?, ?>) s.get("labels");
                String service = labels.isEmpty() ? "?" : String.valueOf(labels.values().iterator().next());
                StringBuilder sb = new StringBuilder("metric ").append(m.name()).append(' ').append(service).append(':');
                for (Object pt : (List<?>) s.get("points")) {
                    List<?> tv = (List<?>) pt;
                    sb.append(' ').append(String.valueOf(tv.get(0)), 0, 5).append('=').append(tv.get(1));
                }
                lines.put(service, sb.toString());
            }
            out.addAll(lines.values());
        }
        sources.put("metrics", failed > 0 && failed == props.naive().metrics().size() ? Map.of("ok", false, "error", error)
                : Map.of("ok", true, "series", out.size()));
        if (failed > 0 && failed < props.naive().metrics().size()) {
            sources.put("span metrics", Map.of("ok", false, "error", error)); // источник трассировок выключен или отказал
        }
        return out;
    }

    private List<String> logLines(Incident inc, RunOptions options, RunProtocol p, Map<String, Object> sources) {
        Map<String, Object> r = call(p, "query_logs", Map.of("logql", props.naive().logQuery(), "limit", props.naive().logLines()), inc, options);
        if (r.containsKey("error")) {
            sources.put("logs", Map.of("ok", false, "error", String.valueOf(r.get("error"))));
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : (List<?>) r.getOrDefault("lines", List.of())) {
            Map<?, ?> l = (Map<?, ?>) o;
            out.add("log %s %s %s: %s".formatted(l.get("t"), l.get("svc"), l.get("lvl"),
                    String.valueOf(l.get("msg")).replace('\n', ' ').strip()));
        }
        sources.put("logs", Map.of("ok", true, "lines", out.size()));
        return out;
    }

    /** Вызов MCP; отказ источника — это {@code error} в ответе, а не сбой запуска (п. 4.7). */
    private Map<String, Object> call(RunProtocol p, String tool, Map<String, Object> args, Incident inc, RunOptions options) {
        long t0 = System.nanoTime();
        TelemetryMcp.Result r = mcp.callRaw(tool, args, inc, options.conditions());
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("id", "D" + (p.calls.size() + 1));
        c.put("tool", tool);
        c.put("args", args);
        c.put("ok", !r.error());
        c.put("seconds", Math.round((System.nanoTime() - t0) / 1e6) / 1000.0);
        c.put("chars", r.text().length());
        p.calls.add(c);
        if (r.error() && !r.text().startsWith("{")) {
            return Map.of("error", r.text());
        }
        return json.readValue(r.text(), MAP);
    }
}
