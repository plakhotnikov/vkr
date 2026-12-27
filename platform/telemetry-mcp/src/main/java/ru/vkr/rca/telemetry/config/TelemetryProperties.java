package ru.vkr.rca.telemetry.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Подключения к источникам. Значения по умолчанию — {@code stand/port-forward.sh}.
 *
 * @param maxResultChars обрезка огромного результата инструмента (docs/4.4, раздел 5)
 * @param topology источник графа по умолчанию: service_graph | static | none
 * @param topologyFile граф, описанный вручную (для static)
 */
@ConfigurationProperties("vkr.telemetry")
public record TelemetryProperties(
        String cluster,
        String namespace,
        String prometheusUrl,
        String lokiUrl,
        String tempoUrl,
        String alertmanagerUrl,
        String kubeContext,
        int maxResultChars,
        String topology,
        String topologyFile) {
}
