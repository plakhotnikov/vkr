package ru.vkr.rca.app.domain.evaluation;

import java.util.List;

/**
 * Сравнение ответа с эталоном: AC@1, AC@3, группа причины (docs/4.8, раздел 2).
 *
 * @param truthRank место эталонного сервиса; null — не назван
 * @param causeAt1 null — стратегия причину не даёт
 * @param byStep null — стратегия не даёт гипотез по шагам
 */
public record Evaluation(String scenario, String split, List<String> truthServices, String truthCause, List<String> answerServices,
        String answerCause1, boolean hitAt1, boolean hitAt3, Integer truthRank, Boolean causeAt1, List<StepHit> byStep) {
}
