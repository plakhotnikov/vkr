package ru.vkr.rca.telemetry.web;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.telemetry.model.Edge;
import ru.vkr.rca.telemetry.model.K8sEvent;
import ru.vkr.rca.telemetry.provider.AlertmanagerProvider;
import ru.vkr.rca.telemetry.provider.ClusterProvider;
import ru.vkr.rca.telemetry.provider.LogsProvider;
import ru.vkr.rca.telemetry.provider.MetricsProvider;
import ru.vkr.rca.telemetry.provider.TopologyProvider;
import ru.vkr.rca.telemetry.provider.TracesProvider;

/**
 * Проверка технической реализуемости (спринт 2): данные приходят из каждого источника,
 * имена сервисов сопоставляются между источниками, граф сервисов строится.
 */
@RestController
public class FeasibilityController {

    private final MetricsProvider metrics;
    private final LogsProvider logs;
    private final TracesProvider traces;
    private final ClusterProvider cluster;
    private final TopologyProvider topology;
    private final AlertmanagerProvider alerts;

    public FeasibilityController(MetricsProvider metrics, LogsProvider logs, TracesProvider traces,
            ClusterProvider cluster, TopologyProvider topology, AlertmanagerProvider alerts) {
        this.metrics = metrics;
        this.logs = logs;
        this.traces = traces;
        this.cluster = cluster;
        this.topology = topology;
        this.alerts = alerts;
    }

    private static Map<String, Object> section(Supplier<Map<String, Object>> body) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            return Map.of("ok", false, "error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static Map<String, Long> byLabel(List<MetricsProvider.Sample> samples, String label) {
        Map<String, Long> out = new TreeMap<>();
        samples.forEach(s -> out.put(s.labels().getOrDefault(label, "?"), Math.round(s.value())));
        return out;
    }

    @GetMapping("/api/check")
    public Map<String, Object> check(@RequestParam(defaultValue = "10") int minutes) {
        Instant end = Instant.now();
        Instant start = end.minus(Duration.ofMinutes(minutes));
        Map<String, Object> sources = new LinkedHashMap<>();

        sources.put("prometheus", section(() -> {
            Map<String, Object> m = new LinkedHashMap<>(metrics.health());
            Map<String, Long> calls = byLabel(metrics.queryInstant(
                    "sum by (service_name) (increase(traces_span_metrics_calls_total[%dm]))".formatted(minutes), end), "service_name");
            Map<String, Long> errors = byLabel(metrics.queryInstant(
                    "sum by (service_name) (increase(traces_span_metrics_calls_total{status_code=\"STATUS_CODE_ERROR\"}[%dm])) > 0".formatted(minutes), end), "service_name");
            m.put("metric_names", metrics.queryInstant("count(count by (__name__) ({__name__=~\".+\"}))", end).getFirst().value());
            m.put("services", new TreeSet<>(calls.keySet()));
            m.put("span_calls", calls);
            m.put("span_errors", errors);
            return m;
        }));
        sources.put("loki", section(() -> {
            Map<String, Object> m = new LinkedHashMap<>(logs.health());
            m.put("services", new TreeSet<>(logs.services(start, end)));
            m.put("lines", byLabel(logs.metric(
                    "sum by (service_name) (count_over_time({service_name=~\".+\"}[%dm]))".formatted(minutes), end), "service_name"));
            m.put("with_trace_id", byLabel(logs.metric(
                    "sum by (service_name) (count_over_time({service_name=~\".+\"} | trace_id != \"\" [%dm]))".formatted(minutes), end), "service_name"));
            m.put("sample_error_lines", logs.query("{service_name=~\".+\"} |~ \"(?i)error\"", start, end, 3).stream()
                    .map(l -> Map.of("svc", String.valueOf(l.s().service()), "lvl", String.valueOf(l.level()),
                            "trace_id", String.valueOf(l.traceId()),
                            "msg", l.message().substring(0, Math.min(160, l.message().length()))))
                    .toList());
            return m;
        }));
        sources.put("tempo", section(() -> {
            Map<String, Object> m = new LinkedHashMap<>(traces.health());
            m.put("services", new TreeSet<>(traces.services(start, end)));
            List<Map<String, Object>> found = traces.search("{ status = error }", start, end, 3);
            m.put("error_traces_sample", found.stream().map(t -> Map.of("trace_id", t.get("trace_id"),
                    "root", t.get("root_service"), "ms", t.get("duration_ms"))).toList());
            if (!found.isEmpty()) {
                var spans = traces.trace((String) found.getFirst().get("trace_id"));
                m.put("first_trace_spans", spans.size());
                m.put("first_trace_services", new TreeSet<>(spans.stream().map(s -> String.valueOf(s.s().service())).toList()));
            }
            return m;
        }));
        sources.put("k8s", section(() -> {
            Map<String, Object> m = new LinkedHashMap<>(cluster.health());
            var pods = cluster.pods();
            List<K8sEvent> events = cluster.events(start, end);
            m.put("services", new TreeSet<>(cluster.services().stream().map(s -> (String) s.get("service")).toList()));
            m.put("pods_ready", pods.stream().filter(p -> Boolean.TRUE.equals(p.get("ready"))).count() + "/" + pods.size());
            m.put("events", events.size());
            m.put("event_reasons", new TreeSet<>(events.stream().map(K8sEvent::reason).toList()));
            m.put("events_without_service", events.stream().filter(e -> e.s().service() == null).count());
            return m;
        }));
        sources.put("service_graph", section(() -> {
            List<Edge> edges = topology.edges(start, end);
            List<String> lines = new ArrayList<>();
            edges.forEach(e -> lines.add("%s -> %s [%s] req=%.0f failed=%.0f".formatted(e.client(), e.server(),
                    e.connectionType().isEmpty() ? "sync" : e.connectionType(), e.requests(), e.failed())));
            return Map.of("ok", !edges.isEmpty(), "edges", lines);
        }));
        sources.put("alertmanager", section(() -> {
            Map<String, Object> m = new LinkedHashMap<>(alerts.health());
            m.put("active", alerts.active().stream().map(a -> Map.of("name", a.name(),
                    "service", a.labels().getOrDefault("service_name", ""), "since", a.startsAt().toString())).toList());
            return m;
        }));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("window", List.of(start.toString(), end.toString()));
        report.put("sources", sources);
        report.put("service_matching", matching(sources));
        return report;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> matching(Map<String, Object> sources) {
        Map<String, Set<String>> sets = new LinkedHashMap<>();
        for (String k : List.of("prometheus", "loki", "tempo", "k8s")) {
            Object svc = ((Map<String, Object>) sources.get(k)).get("services");
            if (svc instanceof Set<?> s) {
                sets.put(k, (Set<String>) s);
            }
        }
        Set<String> all = new TreeSet<>();
        sets.values().forEach(all::addAll);
        Map<String, Object> missing = new LinkedHashMap<>();
        sets.forEach((k, v) -> {
            Set<String> diff = new TreeSet<>(all);
            diff.removeAll(v);
            missing.put(k, diff);
        });
        Set<String> graphNodes = new TreeSet<>();
        Object edges = ((Map<String, Object>) sources.get("service_graph")).get("edges");
        if (edges instanceof List<?> l) {
            for (Object e : l) {
                String[] parts = e.toString().split(" \\[")[0].split(" -> ");
                graphNodes.add(parts[0]);
                graphNodes.add(parts[1]);
            }
        }
        graphNodes.removeAll(sets.getOrDefault("k8s", Set.of()));
        return Map.of("all", all, "missing_in", missing, "graph_nodes_not_in_k8s", graphNodes);
    }
}
