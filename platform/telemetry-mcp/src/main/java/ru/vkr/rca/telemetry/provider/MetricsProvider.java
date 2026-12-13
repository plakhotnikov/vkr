package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.telemetry.model.MetricSeries;

/** Источник метрик. Реализация по умолчанию — {@link PrometheusMetricsProvider}. */
public interface MetricsProvider {

    List<MetricSeries> queryRange(String query, Instant start, Instant end, String step);

    List<Sample> queryInstant(String query, Instant at);

    Map<String, Object> health();

    record Sample(Map<String, String> labels, double value) {
    }
}
