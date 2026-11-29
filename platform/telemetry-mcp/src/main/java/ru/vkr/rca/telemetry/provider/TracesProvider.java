package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.telemetry.model.SpanRecord;

/** Источник трассировок. Реализация по умолчанию — {@link TempoTracesProvider}. */
public interface TracesProvider {

    /** Краткие сводки трасс, подходящих под запрос. */
    List<Map<String, Object>> search(String query, Instant start, Instant end, int limit);

    List<SpanRecord> trace(String traceId);

    List<String> services(Instant start, Instant end);

    Map<String, Object> health();
}
