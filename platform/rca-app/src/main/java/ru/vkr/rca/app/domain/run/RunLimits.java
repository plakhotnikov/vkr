package ru.vkr.rca.app.domain.run;

import java.time.Duration;

/** β = (T_max, N_max, C_max) и параметры остановки (docs/4.2, раздел 6; docs/4.4, раздел 5). 0 — не применяется. */
public record RunLimits(int maxSteps, long maxInputTokens, Duration maxTime, long reserveTokens, int stallSteps, int maxOutputTokens) {

    /** Лимиты однократной стратегии: один запрос. */
    public static RunLimits singleRequest(long maxInputTokens, Duration maxTime, int maxOutputTokens) {
        return new RunLimits(1, maxInputTokens, maxTime, 0, 0, maxOutputTokens);
    }
}
