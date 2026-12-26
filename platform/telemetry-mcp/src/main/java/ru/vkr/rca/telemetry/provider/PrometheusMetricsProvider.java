package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.MetricSeries;
import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;

@Component
public class PrometheusMetricsProvider implements MetricsProvider {

    private static final List<String> SERVICE_LABELS = List.of("service_name", "service", "k8s_deployment_name", "job");

    private final RestClient http;
    private final TelemetryProperties props;

    public PrometheusMetricsProvider(TelemetryProperties props) {
        this.props = props;
        this.http = Http.client(props.prometheusUrl());
    }

    private JsonNode get(String path, Map<String, String> params) {
        JsonNode body = http.get().uri(b -> {
            b.path(path);
            // Значения — через переменные шаблона: фигурные скобки PromQL/LogQL иначе примутся за шаблон URI.
            params.keySet().forEach(k -> b.queryParam(k, "{" + k + "}"));
            return b.build(params);
        }).retrieve().onStatus(s -> s.value() == 400 || s.value() == 422, (req, res) -> {
        }).body(JsonNode.class);
        if (body == null || !"success".equals(body.path("status").asString())) {
            throw new IllegalArgumentException("Prometheus: " + (body == null ? "empty" : body.path("error").asString()));
        }
        return body.path("data");
    }

    private ServiceRef service(Map<String, String> labels) {
        String svc = SERVICE_LABELS.stream().map(labels::get).filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
        return new ServiceRef(props.cluster(), labels.getOrDefault("k8s_namespace_name", props.namespace()), svc);
    }

    static Map<String, String> labels(JsonNode metric) {
        Map<String, String> out = new LinkedHashMap<>();
        metric.properties().forEach(e -> out.put(e.getKey(), e.getValue().asString()));
        return out;
    }

    @Override
    public List<MetricSeries> queryRange(String query, Instant start, Instant end, String step) {
        JsonNode data = get("/api/v1/query_range", Map.of(
                "query", query,
                "start", String.valueOf(start.getEpochSecond()),
                "end", String.valueOf(end.getEpochSecond()),
                "step", step == null || step.isBlank() ? Http.stepFor(start, end) : step));
        List<MetricSeries> out = new ArrayList<>();
        int i = 0;
        for (JsonNode r : data.path("result")) {
            Map<String, String> labels = labels(r.path("metric"));
            String name = labels.remove("__name__");
            List<MetricSeries.Point> points = new ArrayList<>();
            for (JsonNode p : r.path("values")) {
                points.add(new MetricSeries.Point(Instant.ofEpochMilli((long) (p.get(0).asDouble() * 1000)), num(p.get(1))));
            }
            out.add(new MetricSeries(service(labels), name == null ? query : name, labels, points,
                    new Provenance("prometheus", query, "series:" + i++)));
        }
        return out;
    }

    @Override
    public List<Sample> queryInstant(String query, Instant at) {
        JsonNode data = get("/api/v1/query", Map.of("query", query, "time", String.valueOf(at.getEpochSecond())));
        List<Sample> out = new ArrayList<>();
        if ("scalar".equals(data.path("resultType").asString())) {
            out.add(new Sample(Map.of(), num(data.path("result").get(1))));
            return out;
        }
        for (JsonNode r : data.path("result")) {
            out.add(new Sample(labels(r.path("metric")), num(r.path("value").get(1))));
        }
        return out;
    }

    /**
     * Значение точки: Prometheus отдаёт его строкой, в том числе «NaN» и «+Inf» (0/0, histogram_quantile
     * без трафика). Jackson 3 {@code asDouble()} такие строки не принимает — разбираем сами.
     */
    static double num(JsonNode v) {
        if (v.isNumber()) {
            return v.asDouble();
        }
        return switch (v.asString()) {
            case "+Inf", "Inf" -> Double.POSITIVE_INFINITY;
            case "-Inf" -> Double.NEGATIVE_INFINITY;
            default -> Double.parseDouble(v.asString()); // «NaN» Java разбирает сама
        };
    }

    @Override
    public Map<String, Object> health() {
        JsonNode data = get("/api/v1/status/buildinfo", Map.of());
        return Map.of("ok", true, "version", data.path("version").asString());
    }
}
