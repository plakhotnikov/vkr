package ru.vkr.rca.app.domain.run;

import java.util.Arrays;

/** Почему запуск закончился (docs/4.4, раздел 5). */
public enum StopReason {
    /** Модель сама дала итоговый ответ. */
    FINAL_ANSWER("final_answer"),
    /** S1: ответ — подозреваемые по правилам. */
    RULES("rules"),
    /** Платформа потребовала ответ: лимит шагов, токенов, времени или «топчется». */
    MAX_STEPS("max_steps"), TOKEN_BUDGET("token_budget"), TIME_BUDGET("time_budget"), STALL("stall"),
    /** Ответа нет. */
    MAX_STEPS_NO_ANSWER("max_steps_no_answer"), NO_ANSWER("no_answer"), ERROR("error");

    private final String code;

    StopReason(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static StopReason of(String code) {
        return code == null ? null : Arrays.stream(values()).filter(r -> r.code.equals(code)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("нет причины остановки " + code));
    }
}
