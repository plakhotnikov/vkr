package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;
import ru.vkr.rca.telemetry.model.SpanRecord;

/** Tempo: трассировки (TraceQL). */
@Component
public class TempoTracesProvider implements TracesProvider {

    private static final List<String> KEPT_ATTR_PREFIXES = List.of("http.", "rpc.", "db.", "messaging.", "server.", "error",
            "exception", "app.", "peer.");

    private final RestClient http;
    private final TelemetryProperties props;

    public TempoTracesProvider(TelemetryProperties props) {
        this.props = props;
        this.http = Http.client(props.tempoUrl());
    }

    static Object value(JsonNode v) {
        for (String k : List.of("stringValue", "intValue", "doubleValue", "boolValue")) {
            if (v.has(k)) {
                return v.get(k).isNumber() || v.get(k).isBoolean() ? v.get(k).asString() : v.get(k).asString();
            }
        }
        return null;
    }

    static Map<String, Object> attrs(JsonNode items) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (JsonNode a : items) {
            out.put(a.path("key").asString(), value(a.path("value")));
        }
        return out;
    }

    @Override
    public List<Map<String, Object>> search(String query, Instant start, Instant end, int limit) {
        JsonNode body = http.get().uri(b -> b.path("/api/search")
                .queryParam("q", "{q}")
                .queryParam("start", start.getEpochSecond())
                .queryParam("end", end.getEpochSecond())
                .queryParam("limit", limit)
                .queryParam("spss", 5)
                .build(query))
                .retrieve().onStatus(s -> s.value() == 400, (req, res) -> {
                    throw new IllegalArgumentException("Tempo: " + new String(res.getBody().readAllBytes()).trim());
                }).body(JsonNode.class);
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode t : body.path("traces")) {
            List<Map<String, Object>> spans = new ArrayList<>();
            JsonNode sets = t.has("spanSets") ? t.path("spanSets") : null;
            List<JsonNode> setList = new ArrayList<>();
            if (sets != null) {
                sets.forEach(setList::add);
            } else if (t.has("spanSet")) {
                setList.add(t.path("spanSet"));
            }
            for (JsonNode ss : setList) {
                for (JsonNode sp : ss.path("spans")) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("span_id", sp.path("spanID").asString());
                    m.put("name", sp.path("name").asString());
                    m.put("duration_ms", Math.round(sp.path("durationNanos").asLong() / 1e4) / 100.0);
                    m.putAll(attrs(sp.path("attributes")));
                    spans.add(m);
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("trace_id", t.path("traceID").asString());
            m.put("root_service", t.path("rootServiceName").asString());
            m.put("root_name", t.path("rootTraceName").asString());
            m.put("start", Instant.ofEpochSecond(0, t.path("startTimeUnixNano").asLong()).toString());
            m.put("duration_ms", t.path("durationMs").asLong());
            m.put("matched_spans", spans);
            out.add(m);
        }
        return out;
    }

    @Override
    public List<SpanRecord> trace(String traceId) {
        JsonNode body = http.get().uri("/api/v2/traces/{id}", traceId).retrieve().body(JsonNode.class);
        JsonNode root = body.has("trace") ? body.path("trace") : body;
        JsonNode batches = root.has("resourceSpans") ? root.path("resourceSpans") : root.path("batches");
        List<SpanRecord> out = new ArrayList<>();
        for (JsonNode rs : batches) {
            Map<String, Object> res = attrs(rs.path("resource").path("attributes"));
            ServiceRef s = new ServiceRef(props.cluster(),
                    String.valueOf(res.getOrDefault("k8s.namespace.name", props.namespace())),
                    (String) res.get("service.name"));
            for (JsonNode scope : rs.path("scopeSpans")) {
                for (JsonNode sp : scope.path("spans")) {
                    long startNs = sp.path("startTimeUnixNano").asLong();
                    long endNs = sp.path("endTimeUnixNano").asLong();
                    Map<String, Object> kept = new LinkedHashMap<>();
                    attrs(sp.path("attributes")).forEach((k, v) -> {
                        if (KEPT_ATTR_PREFIXES.stream().anyMatch(k::startsWith)) {
                            kept.put(k, v);
                        }
                    });
                    String parent = sp.path("parentSpanId").asString();
                    out.add(new SpanRecord(traceId, sp.path("spanId").asString(), parent.isBlank() ? null : parent, s,
                            sp.path("name").asString(), Instant.ofEpochSecond(0, startNs),
                            Math.round((endNs - startNs) / 1e4) / 100.0,
                            sp.path("status").path("code").asString("STATUS_CODE_UNSET"), kept,
                            new Provenance("tempo", "trace:" + traceId, sp.path("spanId").asString())));
                }
            }
        }
        out.sort(Comparator.comparing(SpanRecord::t));
        return out;
    }

    @Override
    public List<String> services(Instant start, Instant end) {
        JsonNode body = http.get().uri(b -> b.path("/api/v2/search/tag/resource.service.name/values")
                .queryParam("start", start.getEpochSecond()).queryParam("end", end.getEpochSecond()).build())
                .retrieve().body(JsonNode.class);
        List<String> out = new ArrayList<>();
        body.path("tagValues").forEach(n -> out.add(n.path("value").asString()));
        out.sort(String::compareTo);
        return out;
    }

    @Override
    public Map<String, Object> health() {
        String ready = http.get().uri("/ready").retrieve().body(String.class);
        return Map.of("ok", ready != null && ready.trim().equals("ready"), "status", String.valueOf(ready).trim());
    }
}
