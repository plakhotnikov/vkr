package ru.vkr.rca.telemetry.tools;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Условие запуска «источник недоступен» (п. 4.7): платформа перечисляет отключённые источники в
 * {@code _meta["vkr/disabledSources"]}, и вызовы к ним завершаются ошибкой, как при настоящем отказе.
 *
 * <ul>
 * <li>{@code logs} — нет Loki;</li>
 * <li>{@code metrics} — нет Prometheus: с ним пропадают и метрики спанов, и граф из трасс;</li>
 * <li>{@code traces} — трассировок нет вообще: ни Tempo, ни посчитанных по спанам метрик и графа;</li>
 * <li>{@code k8s} — нет доступа к Kubernetes API.</li>
 * </ul>
 */
public record SourceGate(Set<String> disabled) {

    public static final String LOGS = "logs", METRICS = "metrics", TRACES = "traces", K8S = "k8s";
    public static final Set<String> ALL = Set.of(LOGS, METRICS, TRACES, K8S);
    public static final SourceGate OPEN = new SourceGate(Set.of());

    /** Метрики, которые Collector считает по спанам: без трассировок их нет. */
    private static final String SPAN_DERIVED = "traces_";

    public static class SourceUnavailable extends RuntimeException {
        public SourceUnavailable(String source) {
            super("source '" + source + "' is unavailable");
        }
    }

    public static SourceGate of(String csv) {
        if (csv == null || csv.isBlank()) {
            return OPEN;
        }
        Set<String> s = Arrays.stream(csv.split(",")).map(String::strip).filter(x -> !x.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
        if (!ALL.containsAll(s)) {
            throw new IllegalArgumentException("неизвестный источник в " + s + ", есть: " + new TreeSet<>(ALL));
        }
        return new SourceGate(s);
    }

    public void require(String source) {
        if (disabled.contains(source)) {
            throw new SourceUnavailable(source);
        }
    }

    /** PromQL: сам Prometheus и, если запрос берёт метрики спанов, — трассировки. */
    public void requireForPromql(String promql) {
        require(METRICS);
        if (spanDerived(promql)) {
            require(TRACES);
        }
    }

    public static boolean spanDerived(String promql) {
        return promql.contains(SPAN_DERIVED);
    }

    public String key() {
        return String.join(",", new TreeSet<>(disabled));
    }
}
