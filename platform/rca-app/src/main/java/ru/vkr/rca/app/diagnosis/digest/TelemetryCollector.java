package ru.vkr.rca.app.diagnosis.digest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.domain.graph.CallGraph;
import ru.vkr.rca.app.domain.incident.Incident.Window;
import ru.vkr.rca.app.domain.ranking.Signal;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.SourceStatus;

/** Сбор данных инцидента через сервер телеметрии: сигналы за W и B, граф сервисов за B и W. */
@Component
class TelemetryCollector {

    private static final Logger log = LoggerFactory.getLogger(TelemetryCollector.class);

    private static final String SIGNALS_TOOL = "get_signals";
    private static final String GRAPH_TOOL = "service_graph";

    /** Собранные данные. @param sources состояние источников, в том числе графа */
    record Collected(List<Signal> signals, CallGraph graph, Map<String, SourceStatus> sources) {
    }

    private record SignalsJson(List<Signal> signals, Map<String, SourceStatus> sources) {
    }

    private record GraphJson(List<EdgeJson> edges) {
    }

    /** @param declared true — ребро описано вручную, числа вызовов нет; у обычных рёбер поля нет */
    private record EdgeJson(String client, String server, String type, Double requests, Double failed, Boolean declared) {

        CallGraph.RawEdge toRawEdge() {
            return new CallGraph.RawEdge(client, server, type, requests == null ? 0 : requests, failed == null ? 0 : failed,
                    Boolean.TRUE.equals(declared));
        }
    }

    private final TelemetryGateway telemetry;
    private final RcaProperties.OneShot settings;
    private final JsonMapper json;

    TelemetryCollector(TelemetryGateway telemetry, RcaProperties props, JsonMapper json) {
        this.telemetry = telemetry;
        this.settings = props.oneShot();
        this.json = json;
    }

    /** @throws DiagnosisException сигналы получить не удалось; отказ графа — не ошибка, работаем без него (п. 4.7) */
    Collected collect(DiagnosisRequest request, boolean withGraph, RunJournal journal) {
        PlatformCalls calls = new PlatformCalls(telemetry, request, journal);
        ToolResult found = calls.call(SIGNALS_TOOL, Map.of());
        if (found.error()) {
            throw new DiagnosisException(RunErrorCode.TELEMETRY_FAILED, SIGNALS_TOOL + ": сервер телеметрии вернул ошибку");
        }
        SignalsJson parsed = json.readValue(found.text(), SignalsJson.class);
        List<Signal> signals = new ArrayList<>(parsed.signals() == null ? List.of() : parsed.signals());
        signals.removeIf(s -> settings.ignoreServices().contains(s.service()));
        Map<String, SourceStatus> sources = new LinkedHashMap<>(parsed.sources() == null ? Map.of() : parsed.sources());
        CallGraph graph = withGraph ? graph(calls, request, sources) : CallGraph.EMPTY;
        return new Collected(signals, graph, sources);
    }

    private CallGraph graph(PlatformCalls calls, DiagnosisRequest request, Map<String, SourceStatus> sources) {
        String failure;
        try {
            ToolResult baseline = edges(calls, request.incident().baseline());
            ToolResult window = baseline.error() ? baseline : edges(calls, request.incident().window());
            if (!window.error()) {
                CallGraph graph = CallGraph.of(edges(baseline), edges(window), settings.aliases(), settings.ignoreServices());
                sources.put(GRAPH_TOOL, SourceStatus.graph(graph.edges().size()));
                return graph;
            }
            failure = GRAPH_TOOL + ": " + window.text();
        } catch (RuntimeException e) {
            log.warn("граф сервисов недоступен", e);
            // Текст видит модель: важна исходная причина, а не обёртка.
            Throwable cause = e instanceof DiagnosisException && e.getCause() != null ? e.getCause() : e;
            failure = String.valueOf(cause.getMessage());
        }
        sources.put(GRAPH_TOOL, SourceStatus.unavailable(failure));
        return CallGraph.EMPTY;
    }

    private static ToolResult edges(PlatformCalls calls, Window window) {
        return calls.call(GRAPH_TOOL, Map.of("start", window.start().toString(), "end", window.end().toString()));
    }

    private List<CallGraph.RawEdge> edges(ToolResult result) {
        List<EdgeJson> edges = json.readValue(result.text(), GraphJson.class).edges();
        return edges == null ? List.of()
                : edges.stream().map(EdgeJson::toRawEdge).toList();
    }
}
