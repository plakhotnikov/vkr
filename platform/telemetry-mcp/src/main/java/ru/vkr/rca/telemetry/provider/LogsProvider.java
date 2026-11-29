package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.telemetry.model.LogRecord;

/** Источник логов. Реализация по умолчанию — {@link LokiLogsProvider}. */
public interface LogsProvider {

    List<LogRecord> query(String query, Instant start, Instant end, int limit);

    List<MetricsProvider.Sample> metric(String query, Instant at);

    List<String> services(Instant start, Instant end);

    Map<String, Object> health();
}
