package ru.vkr.rca.app.run;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Условия запуска (п. 4.7), одинаково применимы к S1–S5: какие источники считать недоступными и
 * откуда брать граф. Это не стратегия: алгоритм тот же, меняется то, что ему доступно.
 *
 * @param disabledSources logs | metrics | traces | k8s
 * @param topology service_graph | static | none; null — по конфигурации MCP-сервера
 */
public record RunConditions(List<String> disabledSources, String topology) {

    private static final List<String> SOURCES = List.of("k8s", "logs", "metrics", "traces");
    private static final List<String> TOPOLOGIES = List.of("none", "service_graph", "static");

    public static final RunConditions NONE = new RunConditions(List.of(), null);

    public RunConditions {
        disabledSources = disabledSources == null ? List.of() : disabledSources.stream().distinct().sorted().toList();
        topology = topology == null || topology.isBlank() ? null : topology;
        if (!SOURCES.containsAll(disabledSources)) {
            throw new IllegalArgumentException("disabledSources: есть только " + SOURCES + ", получено " + disabledSources);
        }
        if (topology != null && !TOPOLOGIES.contains(topology)) {
            throw new IllegalArgumentException("topology: есть только " + TOPOLOGIES + ", получено " + topology);
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isDefault() {
        return disabledSources.isEmpty() && topology == null;
    }

    /** Поля {@code _meta} вызова MCP: модель их не видит. */
    public Map<String, String> meta() {
        Map<String, String> m = new TreeMap<>();
        if (!disabledSources.isEmpty()) {
            m.put("vkr/disabledSources", String.join(",", disabledSources));
        }
        if (topology != null) {
            m.put("vkr/topology", topology);
        }
        return m;
    }
}
