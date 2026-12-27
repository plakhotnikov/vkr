package ru.vkr.rca.app.run;

import java.util.Set;

import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.incident.Incident;

/**
 * Стратегия диагностики. Новая стратегия — новый компонент с этим интерфейсом: запуск, протокол,
 * оценка и хранение общие ({@link Investigations}).
 */
public interface DiagnosisStrategy {

    /** Обозначения, под которыми стратегия запускается: S1, S2, … */
    Set<String> ids();

    /**
     * Проводит диагностику и заполняет протокол: модель, лимиты, шаги, вызовы, расход, ответ.
     * Исключение — неудачный запуск: протокол с ошибкой всё равно сохраняется.
     */
    void diagnose(Incident incident, String id, RunOptions options, RunProtocol p);
}
