package ru.vkr.rca.app;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;

public final class TestData {

    public static final Instant T0 = Instant.parse("2026-12-26T12:00:00Z");

    private TestData() {
    }

    public static Alert alert(String name, String service, Instant at) {
        return new Alert(name, Map.of("alertname", name, "service_name", service, "namespace", "otel-demo"), "critical", at, "firing",
                Map.of("summary", name + " " + service));
    }

    public static Incident incident(String id) {
        return Incident.fromAlerts(id, List.of(alert("HighErrorRate", "checkout", T0)), T0.plusSeconds(120), Duration.ofMinutes(15),
                Duration.ofHours(1));
    }

    public static RcaProperties props(String holmesCommand) {
        return new RcaProperties("../../scenarios", false, "S4", Duration.ofMinutes(15), Duration.ofHours(1),
                new RcaProperties.Llm("http://localhost:1", "k", "m", "low", null, null),
                new RcaProperties.Limits(4, 120000, Duration.ofMinutes(5), 1000, 3, 4000),
                new RcaProperties.OneShot(3, 1, 0.8, 0.3, 5, 0.5, 0.8, 8000, 4000, Map.of(), List.of(), 25),
                new RcaProperties.Naive("{a=\"b\"}", 100, "60s", 0.5, List.of(new RcaProperties.RawMetric("cpu", "cpu_query"))),
                new RcaProperties.Holmes(holmesCommand, 5, Duration.ofSeconds(20)));
    }
}
