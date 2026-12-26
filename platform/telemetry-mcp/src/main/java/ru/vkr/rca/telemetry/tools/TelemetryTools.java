package ru.vkr.rca.telemetry.tools;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.mcp.annotation.McpMeta;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import ru.vkr.rca.telemetry.model.Edge;
import ru.vkr.rca.telemetry.model.LogRecord;
import ru.vkr.rca.telemetry.model.MetricSeries;
import ru.vkr.rca.telemetry.model.SpanRecord;
import ru.vkr.rca.telemetry.model.TimeRange;
import ru.vkr.rca.telemetry.provider.AlertmanagerProvider;
import ru.vkr.rca.telemetry.provider.ClusterProvider;
import ru.vkr.rca.telemetry.provider.LogsProvider;
import ru.vkr.rca.telemetry.provider.MetricsProvider;
import ru.vkr.rca.telemetry.provider.Topologies;
import ru.vkr.rca.telemetry.provider.TracesProvider;
import ru.vkr.rca.telemetry.signals.Signal;
import ru.vkr.rca.telemetry.signals.SignalExtractor;

/**
 * Инструменты MCP (docs/4.4, раздел 5). Правила ограждения: только чтение; время запроса не позже
 * конца окна W — его передаёт платформа в {@code _meta["vkr/windowEnd"]}; огромный результат обрезается.
 */
@Component
public class TelemetryTools {

    public static final String META_WINDOW_START = "vkr/windowStart";
    public static final String META_WINDOW_END = "vkr/windowEnd";
    /** Начало базового окна B (конец B = начало W). По умолчанию — за час до начала W. */
    public static final String META_BASELINE_START = "vkr/baselineStart";
    /** Вызов от платформы, не от модели: результат не обрезается (модель _meta не задаёт). */
    public static final String META_RAW = "vkr/raw";
    /** Условия запуска: недоступные источники через запятую ({@link SourceGate}) и источник графа. */
    public static final String META_DISABLED = "vkr/disabledSources";
    public static final String META_TOPOLOGY = "vkr/topology";
    private static final Duration DEFAULT_SPAN = Duration.ofMinutes(30);
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter HMS_MS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final MetricsProvider metrics;
    private final LogsProvider logs;
    private final TracesProvider traces;
    private final ClusterProvider cluster;
    private final Topologies topology;
    private final AlertmanagerProvider alerts;
    private final ResultClipper clipper;
    private final SignalExtractor signals;

    public TelemetryTools(MetricsProvider metrics, LogsProvider logs, TracesProvider traces, ClusterProvider cluster,
            Topologies topology, AlertmanagerProvider alerts, ResultClipper clipper, SignalExtractor signals) {
        this.signals = signals;
        this.metrics = metrics;
        this.logs = logs;
        this.traces = traces;
        this.cluster = cluster;
        this.topology = topology;
        this.alerts = alerts;
        this.clipper = clipper;
    }

    private static String meta(McpMeta meta, String key) {
        Object v = meta == null ? null : meta.get(key);
        return v == null ? null : v.toString();
    }

    private static SourceGate gate(McpMeta meta) {
        return SourceGate.of(meta(meta, META_DISABLED));
    }

    /** Рёбра графа с учётом условий запуска: граф из трасс требует Prometheus и трассировок. */
    private List<Edge> graph(McpMeta meta, Instant start, Instant end) {
        String name = topology.nameOr(meta(meta, META_TOPOLOGY));
        if ("service_graph".equals(name)) {
            gate(meta).require(SourceGate.METRICS);
            gate(meta).require(SourceGate.TRACES);
        }
        return topology.edges(name, start, end);
    }

    private static TimeRange range(String start, String end, McpMeta meta) {
        String windowStart = meta(meta, META_WINDOW_START);
        TimeRange r = TimeRange.resolve(start, end, meta(meta, META_WINDOW_END), DEFAULT_SPAN);
        if ((start == null || start.isBlank()) && windowStart != null) {
            r = TimeRange.resolve(windowStart, end, meta(meta, META_WINDOW_END), DEFAULT_SPAN);
        }
        return r;
    }

    private String run(java.util.function.Supplier<Object> body) {
        return run(body, null);
    }

    private String run(java.util.function.Supplier<Object> body, McpMeta meta) {
        boolean raw = "true".equals(meta(meta, META_RAW));
        try {
            return raw ? clipper.json(body.get()) : clipper.clip(body.get());
        } catch (RuntimeException e) {
            // Ошибку источника отдаём модели текстом: она может исправить запрос.
            return clipper.clip(Map.of("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    @McpTool(name = "incident_window", description = "Return the fixed analysis window W of the current incident (UTC).",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String incidentWindow(McpMeta meta) {
        TimeRange r = range(null, null, meta);
        return run(() -> Map.of("start", r.start().toString(), "end", r.end().toString()));
    }

    @McpTool(name = "query_metrics", description = """
            Run a PromQL range query against Prometheus. Returns series with labels and [time, value] points.
            Useful metrics: traces_span_metrics_calls_total{service_name,span_name,status_code,span_kind},
            traces_span_metrics_duration_milliseconds_bucket, traces_service_graph_request_total{client,server},
            k8s_container_restarts, k8s_pod_memory_working_set_bytes, k8s_pod_cpu_usage, kafka_consumer_group_lag.
            Prefer aggregations (sum by / rate / histogram_quantile) to keep the output small.""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String queryMetrics(
            @McpToolParam(description = "PromQL expression") String promql,
            @McpToolParam(required = false, description = "Start: ISO-8601, unix seconds or relative like '-30m' (default: window start)") String start,
            @McpToolParam(required = false, description = "End: ISO-8601, unix seconds or relative (default and maximum: window end)") String end,
            @McpToolParam(required = false, description = "Resolution step like '30s' (default: ~60 points)") String step,
            McpMeta meta) {
        TimeRange r = range(start, end, meta);
        return run(() -> {
            gate(meta).requireForPromql(promql);
            List<Map<String, Object>> series = new ArrayList<>();
            for (MetricSeries s : metrics.queryRange(promql, r.start(), r.end(), step)) {
                List<List<Object>> pts = new ArrayList<>();
                for (MetricSeries.Point p : s.points()) {
                    pts.add(List.of(HMS.format(p.t()), Math.round(p.v() * 1e4) / 1e4));
                }
                series.add(Map.of("labels", s.labels(), "points", pts));
            }
            return Map.of("query", promql, "start", r.start().toString(), "end", r.end().toString(), "series", series);
        }, meta);
    }

    @McpTool(name = "query_logs", description = """
            Run a LogQL query against Loki. Stream labels: service_name, k8s_namespace_name. The level is
            structured metadata detected_level, not a stream label: filter it after a pipe, case-insensitively
            (INFO/info/Information differ between services), e.g.
            {service_name="checkout"} | detected_level=~"(?i)warn|error". Line filters are case-sensitive:
            prefer |~ "(?i)error|fail|exception". A metric LogQL query (e.g.
            sum by (service_name) (count_over_time({service_name=~".+"} | detected_level=~"(?i)error" [5m]))) returns values at the window end.""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String queryLogs(
            @McpToolParam(description = "LogQL expression") String logql,
            @McpToolParam(required = false, description = "Start (see query_metrics)") String start,
            @McpToolParam(required = false, description = "End (see query_metrics)") String end,
            @McpToolParam(required = false, description = "Max log lines, default 50, max 200") Integer limit,
            McpMeta meta) {
        TimeRange r = range(start, end, meta);
        String q = logql.strip();
        int max = "true".equals(meta(meta, META_RAW)) ? 2000 : 200;
        return run(() -> {
            gate(meta).require(SourceGate.LOGS);
            if (q.matches("^(sum|count|rate|topk|bottomk|avg|max|min|bytes|quantile)\\b.*")) {
                return Map.of("query", q, "at", r.end().toString(), "result", logs.metric(q, r.end()));
            }
            int n = Math.min(limit == null ? 50 : limit, max);
            List<Map<String, Object>> lines = new ArrayList<>();
            for (LogRecord l : logs.query(q, r.start(), r.end(), n)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("t", HMS_MS.format(l.t()));
                m.put("svc", l.s().service());
                m.put("lvl", l.level());  // уже нормализован провайдером
                m.put("msg", l.message().length() > 400 ? l.message().substring(0, 400) : l.message());
                if (l.traceId() != null) {
                    m.put("trace", l.traceId());
                }
                lines.add(m);
            }
            return Map.of("query", q, "start", r.start().toString(), "end", r.end().toString(), "lines", lines);
        }, meta);
    }

    @McpTool(name = "query_traces", description = """
            Search traces in Tempo with TraceQL, e.g. { resource.service.name = "payment" && status = error }
            or { duration > 2s }. Returns trace summaries with matched spans; use get_trace for a full trace.""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String queryTraces(
            @McpToolParam(description = "TraceQL expression") String traceql,
            @McpToolParam(required = false, description = "Start (see query_metrics)") String start,
            @McpToolParam(required = false, description = "End (see query_metrics)") String end,
            @McpToolParam(required = false, description = "Max traces, default 10, max 30") Integer limit,
            McpMeta meta) {
        TimeRange r = range(start, end, meta);
        return run(() -> {
            gate(meta).require(SourceGate.TRACES);
            return Map.of("query", traceql, "traces", traces.search(traceql, r.start(), r.end(), Math.min(limit == null ? 10 : limit, 30)));
        });
    }

    @McpTool(name = "get_trace", description = "Return all spans of one trace (service, operation, duration, status, key attributes) in time order.",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String getTrace(@McpToolParam(description = "Trace id (hex)") String traceId, McpMeta meta) {
        return run(() -> {
            gate(meta).require(SourceGate.TRACES);
            List<Map<String, Object>> spans = new ArrayList<>();
            for (SpanRecord s : traces.trace(traceId)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", s.spanId());
                m.put("parent", s.parentId());
                m.put("svc", s.s().service());
                m.put("op", s.operation());
                m.put("ms", s.durationMs());
                m.put("status", s.status());
                if (!s.attributes().isEmpty()) {
                    m.put("attrs", s.attributes());
                }
                spans.add(m);
            }
            return Map.of("trace_id", traceId, "spans", spans);
        });
    }

    @McpTool(name = "k8s_get", description = """
            Read Kubernetes state of the namespace: 'services' (deployments, replicas, images),
            'pods' (phase, readiness, restarts, last termination reason such as OOMKilled) or
            'events' (Warning/Normal events within the time range).""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String k8sGet(
            @McpToolParam(description = "One of: services, pods, events") String kind,
            @McpToolParam(required = false, description = "Start for events (see query_metrics)") String start,
            @McpToolParam(required = false, description = "End for events (see query_metrics)") String end,
            McpMeta meta) {
        TimeRange r = range(start, end, meta);
        return run(() -> k8s(kind, r, gate(meta)));
    }

    private Object k8s(String kind, TimeRange r, SourceGate gate) {
        gate.require(SourceGate.K8S);
        return switch (kind) {
            case "services" -> cluster.services();
            case "pods" -> cluster.pods();
            case "events" -> cluster.events(r.start(), r.end()).stream().map(e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("t", HMS.format(e.t()));
                m.put("svc", e.s().service());
                m.put("type", e.type());
                m.put("reason", e.reason());
                m.put("obj", e.object());
                m.put("msg", e.message());
                return m;
            }).toList();
            default -> throw new IllegalArgumentException("kind must be services, pods or events");
        };
    }

    @McpTool(name = "service_graph", description = """
            Return the observed call graph: edges client -> server with request and failed counts for the
            time range (from traces) or declared edges without statistics (from a hand-written file).""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String serviceGraph(
            @McpToolParam(required = false, description = "Start (see query_metrics)") String start,
            @McpToolParam(required = false, description = "End (see query_metrics)") String end,
            McpMeta meta) {
        TimeRange r = range(start, end, meta);
        return run(() -> Map.of("start", r.start().toString(), "end", r.end().toString(),
                "edges", graph(meta, r.start(), r.end()).stream().map(TelemetryTools::edge).toList()), meta);
    }

    @McpTool(name = "get_neighbors", description = """
            Return upstream callers and downstream dependencies of a service with request/failed counts
            for the incident window and for the baseline hour before it.""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String getNeighbors(@McpToolParam(description = "Service name") String service, McpMeta meta) {
        TimeRange w = range(null, null, meta);
        return run(() -> Map.of(
                "window", neighbors(meta, service, w.start(), w.end()),
                "baseline", neighbors(meta, service, w.start().minus(Duration.ofHours(1)), w.start())));
    }

    @McpTool(name = "get_signals", description = """
            Return precomputed anomaly signals for the incident window: what differs from the baseline hour
            before it. Each signal: service, type (metric | log | span | k8s), score 0..1 (1 = very anomalous),
            one-line summary and the source query. Sorted by score. Cheap: start here, then drill down.""",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String getSignals(
            @McpToolParam(required = false, description = "Only this service (default: all services)") String service,
            @McpToolParam(required = false, description = "Minimal score, default 0.3") Double minScore,
            @McpToolParam(required = false, description = "Max signals, default 30") Integer limit,
            McpMeta meta) {
        TimeRange w = range(null, null, meta);
        String bs = meta(meta, META_BASELINE_START);
        Instant baseStart = bs == null ? w.start().minus(Duration.ofHours(1)) : Instant.parse(bs);
        boolean raw = "true".equals(meta(meta, META_RAW));
        return run(() -> {
            SignalExtractor.Report r = signals.extract(w.start(), w.end(), baseStart, gate(meta));
            double min = minScore == null ? (raw ? 0 : 0.3) : minScore;
            int n = limit == null ? (raw ? Integer.MAX_VALUE : 30) : limit;
            List<Map<String, Object>> list = r.signals().stream()
                    .filter(s -> service == null || service.isBlank() || service.equals(s.service()))
                    .filter(s -> s.score() >= min).limit(n).map(s -> signal(s, raw)).toList();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("window", List.of(r.windowStart().toString(), r.windowEnd().toString()));
            out.put("baseline", List.of(r.baselineStart().toString(), r.baselineEnd().toString()));
            out.put("signals", list);
            out.put("total", r.signals().size());
            out.put("sources", r.sources());
            if (raw) {
                out.put("seconds", r.seconds());
                out.put("settings", r.settings());
            }
            return out;
        }, meta);
    }

    private static Map<String, Object> signal(Signal s, boolean raw) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("service", s.service());
        m.put("type", s.type());
        m.put("score", s.score());
        m.put("summary", s.summary());
        m.put("source", s.rho().provider() + ": " + s.rho().query());
        if (raw) {
            m.put("rho", s.rho());
            m.put("details", s.details());
        }
        return m;
    }

    @McpTool(name = "list_alerts", description = "Return currently firing Alertmanager alerts (name, labels, start time, annotations).",
            annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    public String listAlerts() {
        return run(alerts::active);
    }

    private Map<String, Object> neighbors(McpMeta meta, String service, Instant start, Instant end) {
        List<Edge> edges = graph(meta, start, end);
        return Map.of(
                "upstream", edges.stream().filter(e -> e.server().equals(service)).map(TelemetryTools::edge).toList(),
                "downstream", edges.stream().filter(e -> e.client().equals(service)).map(TelemetryTools::edge).toList());
    }

    private static Map<String, Object> edge(Edge e) {
        String type = e.connectionType().isEmpty() ? "sync" : e.connectionType();
        return e.declared() ? Map.of("client", e.client(), "server", e.server(), "type", type, "declared", true)
                : Map.of("client", e.client(), "server", e.server(), "type", type, "requests", e.requests(), "failed", e.failed());
    }
}
