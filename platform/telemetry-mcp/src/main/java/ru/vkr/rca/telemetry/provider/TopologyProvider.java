package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.List;

import ru.vkr.rca.telemetry.model.Edge;

/** Источник топологии (docs/4.2, раздел 3): граф сервисов | статический | нет графа. */
public interface TopologyProvider {

    String name();

    List<Edge> edges(Instant start, Instant end);
}
