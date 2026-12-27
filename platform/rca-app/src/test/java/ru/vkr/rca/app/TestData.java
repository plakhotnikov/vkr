package ru.vkr.rca.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.core.io.ClassPathResource;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;

public final class TestData {

    public static final Instant T0 = Instant.parse("2026-12-26T12:00:00Z");
    public static final Duration BEFORE = Duration.ofMinutes(15);
    public static final Duration BASE = Duration.ofHours(1);

    private TestData() {
    }

    /** Метки по алфавиту: их порядок попадает в текст запроса к LLM. */
    public static Alert alert(String name, String service, Instant at) {
        return new Alert(name, new LinkedHashMap<>(new TreeMap<>(Map.of("alertname", name, "service_name", service, "namespace", "otel-demo"))), "critical", at,
                Alert.FIRING, Map.of("summary", name + " " + service));
    }

    public static Incident incident(String id) {
        return Incident.fromAlerts(id, List.of(alert("HighErrorRate", "checkout", T0)), T0.plusSeconds(120), BEFORE, BASE);
    }

    public static RcaProperties props() {
        return props("http://localhost:1", "unused");
    }

    public static RcaProperties props(String llmUrl, String holmesCommand) {
        return new RcaProperties("../../scenarios", false, "S4", BEFORE, BASE, false,
                new RcaProperties.Background(1, 1, Duration.ofSeconds(1)),
                new RcaProperties.Llm(llmUrl, "secret-key", "m", "low", null, Duration.ofSeconds(1), Duration.ofSeconds(1)),
                new RcaProperties.Limits(4, 120000, Duration.ofMinutes(5), 1000, 3, 4000),
                new RcaProperties.OneShot(3, 1, 0.8, 0.3, 5, 0.5, 0.8, 8000, 4000, Map.of("redis", "valkey-cart"), List.of("unknown"), 25),
                new RcaProperties.Naive("{a=\"b\"}", 100, "60s", 0.5, List.of(new RcaProperties.RawMetric("cpu", "cpu_query"))),
                new RcaProperties.Holmes(holmesCommand, 5, Duration.ofSeconds(2)));
    }

    /** Файл из src/test/resources. */
    public static String resource(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
