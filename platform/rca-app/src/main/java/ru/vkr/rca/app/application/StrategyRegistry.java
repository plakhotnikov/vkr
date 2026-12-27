package ru.vkr.rca.app.application;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisStrategy;

/** Стратегии по обозначениям S1…S6. */
@Component
class StrategyRegistry {

    /** Обозначение и реализация: одна реализация может отвечать за несколько стратегий. */
    record NamedStrategy(String id, DiagnosisStrategy implementation) {
    }

    private final Map<String, DiagnosisStrategy> strategies = new TreeMap<>();
    private final String defaultId;

    StrategyRegistry(List<DiagnosisStrategy> implementations, RcaProperties props) {
        for (DiagnosisStrategy strategy : implementations) {
            for (String id : strategy.ids()) {
                if (strategies.put(id, strategy) != null) {
                    throw new IllegalStateException("стратегия " + id + " объявлена дважды");
                }
            }
        }
        this.defaultId = props.autoStrategy();
        if (!strategies.containsKey(defaultId)) {
            throw new IllegalStateException("vkr.rca.auto-strategy: нет стратегии " + defaultId + ", есть " + strategies.keySet());
        }
    }

    List<String> ids() {
        return List.copyOf(strategies.keySet());
    }

    /** @param id без учёта регистра; null — стратегия по умолчанию */
    Optional<NamedStrategy> find(String id) {
        String key = id == null ? defaultId : id.toUpperCase(Locale.ROOT);
        return Optional.ofNullable(strategies.get(key)).map(s -> new NamedStrategy(key, s));
    }
}
