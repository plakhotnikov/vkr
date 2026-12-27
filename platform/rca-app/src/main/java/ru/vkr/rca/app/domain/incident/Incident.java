package ru.vkr.rca.app.domain.incident;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * I = (A, t0, W, B) — docs/4.2, раздел 1. Окна фиксируются при создании: повторы видят те же данные.
 */
public record Incident(String id, List<Alert> alerts, Instant t0, Instant tRun, Window window, Window baseline) {

    public record Window(Instant start, Instant end) {

        public Duration length() {
            return Duration.between(start, end);
        }
    }

    /**
     * @param before Δ_before — сколько захватить до начала инцидента
     * @param base Δ_base — длина базового окна B
     * @throws IllegalArgumentException нет алертов, или их начало позже приёма настолько, что окно W пустое
     */
    public static Incident fromAlerts(String id, List<Alert> alerts, Instant tRun, Duration before, Duration base) {
        if (alerts.isEmpty()) {
            throw new IllegalArgumentException("инцидент без алертов");
        }
        Instant t0 = alerts.stream().map(Alert::startsAt).min(Comparator.naturalOrder()).orElseThrow();
        Instant windowStart = t0.minus(before);
        if (!windowStart.isBefore(tRun)) {
            throw new IllegalArgumentException("начало инцидента " + t0 + " позже момента приёма " + tRun);
        }
        return new Incident(id, List.copyOf(alerts), t0, tRun, new Window(windowStart, tRun),
                new Window(windowStart.minus(base), windowStart));
    }

    /** V_A — сервисы, на которые указывают алерты. */
    public Set<String> alertServices() {
        Set<String> services = new LinkedHashSet<>();
        alerts.forEach(a -> a.service().ifPresent(services::add));
        return services;
    }
}
