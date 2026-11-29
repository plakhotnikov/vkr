package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.telemetry.model.K8sEvent;

/** Состояние кластера: сервисы, поды, события. Реализация по умолчанию — {@link K8sProvider}. */
public interface ClusterProvider {

    List<Map<String, Object>> services();

    List<Map<String, Object>> pods();

    List<K8sEvent> events(Instant start, Instant end);

    Map<String, Object> health();
}
