package ru.vkr.rca.app.domain.answer;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** ~8 групп причин (решение 17). Порядок — как в промптах. */
public enum CauseGroup {
    /** Закончились ресурсы (CPU, память, OOM). */
    RESOURCE_EXHAUSTION,
    /** Зависимость недоступна или отвечает ошибками. */
    DEPENDENCY_FAILURE,
    /** Ошибка в коде сервиса. */
    CODE_ERROR,
    /** Рост задержки (сеть, медленная зависимость). */
    LATENCY,
    /** Проблема с очередью сообщений. */
    MESSAGING,
    /** Неудачный деплой или изменение конфигурации. */
    BAD_DEPLOY_OR_CONFIG,
    /** Перегрузка трафиком. */
    TRAFFIC_OVERLOAD,
    OTHER;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static List<String> codes() {
        return Arrays.stream(values()).map(CauseGroup::code).toList();
    }
}
