package ru.vkr.rca.app.domain.run;

import java.util.Locale;

/** Класс сбоя эксперимента: хранится рядом с безопасным сообщением. */
public enum RunErrorCode {
    LLM_FAILED, LLM_TIMEOUT, LLM_BAD_ANSWER, LLM_EMPTY_ANSWER, TELEMETRY_FAILED, LIMIT_TOO_SMALL, HOLMES_FAILED, HOLMES_TIMEOUT,
    HOLMES_EMPTY_ANSWER, INTERNAL;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static RunErrorCode of(String code) {
        return code == null ? null : valueOf(code.toUpperCase(Locale.ROOT));
    }
}
