package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.Edge;

/**
 * Выбор источника топологии: все {@link TopologyProvider} приложения по имени. Новый источник —
 * новый класс-компонент: инструменты MCP и алгоритмы не меняются (п. 4.7, расширяемость).
 */
@Component
public class Topologies {

    /** Режим «графа нет» — ось эксперимента (решение 12). */
    public static final String NONE = "none";

    private final Map<String, TopologyProvider> byName = new TreeMap<>();
    private final String defaultName;

    public Topologies(List<TopologyProvider> providers, TelemetryProperties props) {
        providers.forEach(p -> byName.put(p.name(), p));
        this.defaultName = props.topology() == null || props.topology().isBlank() ? "service_graph" : props.topology();
        resolve(defaultName);
    }

    private TopologyProvider resolve(String name) {
        if (NONE.equals(name)) {
            return null;
        }
        TopologyProvider p = byName.get(name);
        if (p == null) {
            throw new IllegalArgumentException("нет источника топологии «" + name + "», есть: " + byName.keySet() + ", " + NONE);
        }
        return p;
    }

    /** Имя источника: заданное для вызова или из конфигурации. */
    public String nameOr(String requested) {
        return requested == null || requested.isBlank() ? defaultName : requested;
    }

    public List<Edge> edges(String requested, Instant start, Instant end) {
        TopologyProvider p = resolve(nameOr(requested));
        return p == null ? List.of() : p.edges(start, end);
    }
}
