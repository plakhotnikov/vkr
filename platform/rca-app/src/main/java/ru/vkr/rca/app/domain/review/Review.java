package ru.vkr.rca.app.domain.review;

/**
 * Оценка гипотезы инженером. Все поля, кроме имени, можно не заполнять.
 *
 * @param evidenceSupports данные подтверждают вывод — уровень 3 проверки ссылок (docs/4.4, раздел 4)
 * @param recommendationScore 0 — не туда, 1 — полезная проверка, 2 — подходящее действие (docs/4.8, раздел 2)
 */
public record Review(String engineer, Boolean causeCorrect, Boolean evidenceSupports, Integer recommendationScore, String comment) {
}
