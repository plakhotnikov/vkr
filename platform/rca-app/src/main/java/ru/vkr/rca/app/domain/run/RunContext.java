package ru.vkr.rca.app.domain.run;

import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect;

/**
 * Снимок входа диагностики для протокола. Состав полей у каждой стратегии свой, общее — то, что нужно
 * в ответе на запуск. Сохраняется как JSON.
 */
public interface RunContext {

    default int signalsTotal() {
        return 0;
    }

    /** null — упаковки не было. */
    default Integer signalsPacked() {
        return null;
    }

    default Map<String, SourceStatus> sources() {
        return Map.of();
    }

    default List<Suspect> suspects() {
        return List.of();
    }
}
