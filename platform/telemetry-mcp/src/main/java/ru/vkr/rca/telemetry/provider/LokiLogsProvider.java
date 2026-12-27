package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.LogRecord;
import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;

/** Loki: логи приходят из Collector по OTLP; {@code service_name} — метка потока. */
@Component
public class LokiLogsProvider implements LogsProvider {

    private final RestClient http;
    private final TelemetryProperties props;

    public LokiLogsProvider(TelemetryProperties props) {
        this.props = props;
        this.http = Http.client(props.lokiUrl());
    }

    private JsonNode get(String path, Map<String, String> params) {
        JsonNode body = http.get().uri(b -> {
            b.path(path);
            // Значения — через переменные шаблона: фигурные скобки PromQL/LogQL иначе примутся за шаблон URI.
            params.keySet().forEach(k -> b.queryParam(k, "{" + k + "}"));
            return b.build(params);
        }).retrieve().onStatus(s -> s.value() == 400, (req, res) -> {
            throw new IllegalArgumentException("Loki: " + new String(res.getBody().readAllBytes()).trim());
        }).body(JsonNode.class);
        if (body == null || !"success".equals(body.path("status").asString())) {
            throw new IllegalStateException("Loki: unexpected response");
        }
        return body.path("data");
    }

    @Override
    public List<LogRecord> query(String query, Instant start, Instant end, int limit) {
        JsonNode data = get("/loki/api/v1/query_range", Map.of(
                "query", query,
                "start", String.valueOf(Http.nanos(start)),
                "end", String.valueOf(Http.nanos(end)),
                "limit", String.valueOf(limit),
                "direction", "backward"));
        List<LogRecord> out = new ArrayList<>();
        for (JsonNode stream : data.path("result")) {
            Map<String, String> labels = PrometheusMetricsProvider.labels(stream.path("stream"));
            ServiceRef s = new ServiceRef(props.cluster(), labels.getOrDefault("k8s_namespace_name", props.namespace()),
                    labels.get("service_name"));
            String level = normalizeLevel(firstNonBlank(labels.get("detected_level"), labels.get("severity_text"), labels.get("level")));
            for (JsonNode v : stream.path("values")) {
                String tNs = v.get(0).asString();
                long ns = Long.parseLong(tNs);
                out.add(new LogRecord(s, Instant.ofEpochSecond(0, ns), level, v.get(1).asString(),
                        firstNonBlank(labels.get("trace_id")), new Provenance("loki", query, tNs)));
            }
        }
        out.sort(Comparator.comparing(LogRecord::t).reversed());
        return out.size() > limit ? out.subList(0, limit) : out;
    }

    @Override
    public List<MetricsProvider.Sample> metric(String query, Instant at) {
        JsonNode data = get("/loki/api/v1/query", Map.of("query", query, "time", String.valueOf(Http.nanos(at))));
        List<MetricsProvider.Sample> out = new ArrayList<>();
        for (JsonNode r : data.path("result")) {
            out.add(new MetricsProvider.Sample(PrometheusMetricsProvider.labels(r.path("metric")), PrometheusMetricsProvider.num(r.path("value").get(1))));
        }
        return out;
    }

    @Override
    public List<String> services(Instant start, Instant end) {
        JsonNode body = http.get().uri(b -> b.path("/loki/api/v1/label/service_name/values")
                .queryParam("start", Http.nanos(start)).queryParam("end", Http.nanos(end)).build())
                .retrieve().body(JsonNode.class);
        List<String> out = new ArrayList<>();
        body.path("data").forEach(n -> out.add(n.asString()));
        return out;
    }

    @Override
    public Map<String, Object> health() {
        String ready = http.get().uri("/ready").retrieve().body(String.class);
        return Map.of("ok", ready != null && ready.trim().equals("ready"), "status", String.valueOf(ready).trim());
    }

    /** Нормализация уровня: сервисы демо пишут его по-разному (INFO у checkout, info у payment). */
    static String normalizeLevel(String level) {
        if (level == null) {
            return null;
        }
        String l = level.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (l) {
            case "warning" -> "warn";
            case "err", "fatal", "critical" -> "error";
            default -> l;
        };
    }

    static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }
}
