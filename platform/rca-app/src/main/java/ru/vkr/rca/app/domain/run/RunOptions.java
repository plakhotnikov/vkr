package ru.vkr.rca.app.domain.run;

/**
 * Параметры диагностики.
 *
 * @param maxInputTokens C_max однократных или лимит суммы входных токенов S5; null — из конфигурации
 * @param maxSteps S5 и S6; null — из конфигурации
 */
public record RunOptions(Long maxInputTokens, Integer maxSteps, RunConditions conditions) {

    public static final RunOptions DEFAULT = new RunOptions(null, null, RunConditions.NONE);

    public RunOptions {
        conditions = conditions == null ? RunConditions.NONE : conditions;
    }

    public long maxInputTokensOr(long configured) {
        return maxInputTokens == null ? configured : maxInputTokens;
    }

    public int maxStepsOr(int configured) {
        return maxSteps == null ? configured : maxSteps;
    }
}
