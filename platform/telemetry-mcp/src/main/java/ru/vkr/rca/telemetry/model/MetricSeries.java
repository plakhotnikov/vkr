package ru.vkr.rca.telemetry.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** m = (s, name, unit, [(t_k, v_k)], ρ). */
public record MetricSeries(ServiceRef s, String name, Map<String, String> labels, List<Point> points, Provenance rho) {

    public record Point(Instant t, double v) {
    }
}
