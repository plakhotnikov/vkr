package ru.vkr.rca.app.domain.evaluation;

import java.util.List;

/**
 * Карточка сценария (docs/4.8, раздел 1), заполнена до запусков.
 *
 * @param split train — подбор настроек, test — сравнение
 * @param expectedRules hit | miss — ожидание, справится ли S1; не оценка
 */
public record ScenarioCard(String id, String split, Injection inject, GroundTruth groundTruth, List<String> expectedSymptoms,
        String expectedRules) {

    /** Как включить и выключить поломку (stand/inject.sh). */
    public record Injection(String kind, String name, String value, String restart, String apply, String revert) {
    }

    /** Эталон. @param services составная поломка — засчитывается любой (решение 53) */
    public record GroundTruth(String service, List<String> services, String causeGroup, String subtype, List<String> referenceActions) {

        public List<String> culprits() {
            if (services != null) {
                return services;
            }
            return service == null ? List.of() : List.of(service);
        }
    }
}
