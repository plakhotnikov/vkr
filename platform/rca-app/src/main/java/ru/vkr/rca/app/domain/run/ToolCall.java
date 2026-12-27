package ru.vkr.rca.app.domain.run;

import java.util.Map;

/**
 * Вызов инструмента. Аргументы у каждого инструмента свои, поэтому карта.
 *
 * @param id номер для ссылок: R1… — вызов модели, D1… — сбор данных платформой
 * @param step null — вне шагов
 * @param chars длина полного результата
 * @param result null — результат не сохраняется (сбор платформой)
 */
public record ToolCall(String id, Integer step, String tool, Map<String, Object> args, boolean ok, Double seconds, Integer chars,
        String result) {
}
