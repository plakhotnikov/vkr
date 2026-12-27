package ru.vkr.rca.app.diagnosis;

import java.util.Set;

import ru.vkr.rca.app.domain.run.RunConditions;

/**
 * Стратегия диагностики. Новая стратегия — новый компонент с этим интерфейсом: запуск, протокол,
 * оценка и хранение общие.
 */
public interface DiagnosisStrategy {

    /** Обозначения, под которыми стратегия запускается: S1, S2, … */
    Set<String> ids();

    /** Применимы ли условия запуска. Проверяется до создания инцидента. */
    default boolean supports(RunConditions conditions) {
        return true;
    }

    /**
     * Проводит диагностику. Ход пишет в журнал сразу: при сбое сохранится то, что успели.
     *
     * @throws DiagnosisException эксперимент не удался
     */
    DiagnosisResult diagnose(DiagnosisRequest request, RunJournal journal);
}
