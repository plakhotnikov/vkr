package ru.vkr.rca.app.domain.answer;

import java.util.List;

/**
 * Итог проверки ссылок одной гипотезы.
 *
 * @param hypothesis номер гипотезы с 1
 * @param unknown ссылки, которых нет
 * @param items отметки в порядке {@link Hypothesis#references()}; null — протокол прочитан из хранилища
 */
public record ReferenceCheck(int hypothesis, int refs, int exist, int onTopic, List<String> unknown, List<ReferenceMark> items) {
}
