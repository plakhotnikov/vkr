package ru.vkr.rca.app.domain.run;

import java.util.List;

/**
 * Условия запуска (п. 4.7), одинаково применимы к S1–S5: какие источники считать недоступными и
 * откуда брать граф. Это не стратегия: алгоритм тот же, меняется то, что ему доступно.
 *
 * @param topology null — по конфигурации сервера телеметрии
 */
public record RunConditions(List<TelemetrySource> disabledSources, TopologySource topology) {

    public static final RunConditions NONE = new RunConditions(List.of(), null);

    public RunConditions {
        disabledSources = disabledSources == null ? List.of() : disabledSources.stream().distinct().sorted().toList();
    }

    public boolean unrestricted() {
        return disabledSources.isEmpty() && topology == null;
    }
}
