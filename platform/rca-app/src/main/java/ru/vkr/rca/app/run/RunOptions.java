package ru.vkr.rca.app.run;

/**
 * Параметры запуска.
 *
 * @param maxInputTokens C_max однократных или лимит суммы входных токенов S5; null — из конфигурации
 * @param maxSteps S5 и S6; null — из конфигурации
 * @param scenario id карточки: ответ сравнивается с эталоном; null — без оценки
 * @param series метка серии экспериментов: по ней строится сводка
 */
public record RunOptions(Long maxInputTokens, Integer maxSteps, String scenario, String series, RunConditions conditions) {

    public static final RunOptions DEFAULT = new RunOptions(null, null, null, null, RunConditions.NONE);

    public RunOptions {
        conditions = conditions == null ? RunConditions.NONE : conditions;
    }
}
