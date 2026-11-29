package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.AlertRecord;

/** Alertmanager: активные алерты (ручной запуск и проверка стенда). */
@Component
public class AlertmanagerProvider {

    private final RestClient http;

    public AlertmanagerProvider(TelemetryProperties props) {
        this.http = Http.client(props.alertmanagerUrl());
    }

    public List<AlertRecord> active() {
        JsonNode body = http.get().uri("/api/v2/alerts?active=true&silenced=false").retrieve().body(JsonNode.class);
        List<AlertRecord> out = new ArrayList<>();
        for (JsonNode a : body) {
            Map<String, String> labels = PrometheusMetricsProvider.labels(a.path("labels"));
            out.add(new AlertRecord(labels.getOrDefault("alertname", "?"), labels, labels.get("severity"),
                    Instant.parse(a.path("startsAt").asString()),
                    "active".equals(a.path("status").path("state").asString()) ? "firing" : a.path("status").path("state").asString(),
                    PrometheusMetricsProvider.labels(a.path("annotations"))));
        }
        return out;
    }

    public Map<String, Object> health() {
        http.get().uri("/-/ready").retrieve().toBodilessEntity();
        return Map.of("ok", true);
    }
}
