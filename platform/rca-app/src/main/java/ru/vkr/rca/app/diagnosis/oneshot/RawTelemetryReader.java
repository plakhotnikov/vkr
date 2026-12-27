package ru.vkr.rca.app.diagnosis.oneshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.PlatformCalls;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.domain.run.SourceStatus;

/** Сырые данные окна W для S2: ряды метрик по сервисам и последние строки логов. Отказ источника — не сбой запуска (п. 4.7). */
@Component
class RawTelemetryReader {

    private static final String ERROR = "error";
    private static final int CLOCK_LENGTH = "12:34".length();

    /** Строки для запроса и состояние источников. */
    record RawTelemetry(List<String> metrics, List<String> logs, Map<String, SourceStatus> sources) {
    }

    private final TelemetryGateway telemetry;
    private final RcaProperties.Naive settings;
    private final JsonMapper json;

    RawTelemetryReader(TelemetryGateway telemetry, RcaProperties props, JsonMapper json) {
        this.telemetry = telemetry;
        this.settings = props.naive();
        this.json = json;
    }

    RawTelemetry read(DiagnosisRequest request, RunJournal journal) {
        PlatformCalls calls = new PlatformCalls(telemetry, request, journal);
        Map<String, SourceStatus> sources = new LinkedHashMap<>();
        List<String> metrics = metrics(calls, sources);
        return new RawTelemetry(metrics, logs(calls, sources), sources);
    }

    private List<String> metrics(PlatformCalls calls, Map<String, SourceStatus> sources) {
        List<String> lines = new ArrayList<>();
        int failed = 0;
        String error = null;
        for (RcaProperties.RawMetric metric : settings.metrics()) {
            JsonNode response = response(calls.call("query_metrics", Map.of("promql", metric.query(), "step", settings.step())));
            if (response.has(ERROR)) {
                failed++;
                error = response.get(ERROR).asString();
                continue;
            }
            Map<String, String> byService = new TreeMap<>();
            for (JsonNode series : response.path("series")) {
                String service = series.path("labels").isEmpty() ? "?" : series.path("labels").iterator().next().asString();
                byService.put(service, line(metric.name(), service, series.path("points")));
            }
            lines.addAll(byService.values());
        }
        boolean allFailed = failed > 0 && failed == settings.metrics().size();
        sources.put("metrics", allFailed ? SourceStatus.unavailable(error) : SourceStatus.rawSeries(lines.size()));
        if (failed > 0 && !allFailed) {
            sources.put("span metrics", SourceStatus.unavailable(error)); // источник трассировок выключен или отказал
        }
        return lines;
    }

    private static String line(String metric, String service, JsonNode points) {
        StringBuilder text = new StringBuilder("metric ").append(metric).append(' ').append(service).append(':');
        for (JsonNode point : points) {
            text.append(' ').append(point.get(0).asString(), 0, CLOCK_LENGTH).append('=')
                    .append(point.get(1).isNull() ? "null" : point.get(1).asString());
        }
        return text.toString();
    }

    private List<String> logs(PlatformCalls calls, Map<String, SourceStatus> sources) {
        JsonNode response = response(calls.call("query_logs", Map.of("logql", settings.logQuery(), "limit", settings.logLines())));
        if (response.has(ERROR)) {
            sources.put("logs", SourceStatus.unavailable(response.get(ERROR).asString()));
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (JsonNode line : response.path("lines")) {
            lines.add("log %s %s %s: %s".formatted(text(line, "t"), text(line, "svc"), text(line, "lvl"),
                    text(line, "msg").replace('\n', ' ').strip()));
        }
        sources.put("logs", SourceStatus.rawLines(lines.size()));
        return lines;
    }

    private static String text(JsonNode line, String field) {
        return line.hasNonNull(field) ? line.get(field).asString() : "null";
    }

    private JsonNode response(ToolResult result) {
        return result.error() && !result.text().startsWith("{") ? json.createObjectNode().put(ERROR, result.text())
                : json.readTree(result.text());
    }
}
