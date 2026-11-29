package ru.vkr.rca.app.incident;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * I = (A, t0, W, B) — docs/4.2, раздел 1. Окна фиксируются при создании: повторы видят те же данные.
 */
public record Incident(String id, List<Alert> alerts, Instant t0, Instant tRun, Window window, Window baseline) {

    public record Window(Instant start, Instant end) {
    }

    public static Incident fromAlerts(String id, List<Alert> alerts, Instant tRun, Duration before, Duration base) {
        if (alerts.isEmpty()) {
            throw new IllegalArgumentException("инцидент без алертов");
        }
        Instant t0 = alerts.stream().map(Alert::startsAt).min(Comparator.naturalOrder()).orElseThrow();
        Instant wStart = t0.minus(before);
        return new Incident(id, List.copyOf(alerts), t0, tRun, new Window(wStart, tRun),
                new Window(wStart.minus(base), wStart));
    }
}
