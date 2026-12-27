package ru.vkr.rca.app.domain.run;

import java.util.List;

/**
 * Условия запуска, как они записаны в протоколе. Строки, а не {@link TelemetrySource}: протокол читается,
 * даже если условия записала другая версия.
 *
 * @param topology null — по конфигурации сервера телеметрии
 */
public record RecordedConditions(List<String> disabledSources, String topology) {

    public static RecordedConditions of(RunConditions conditions) {
        return new RecordedConditions(conditions.disabledSources().stream().map(TelemetrySource::code).toList(),
                conditions.topology() == null ? null : conditions.topology().code());
    }
}
