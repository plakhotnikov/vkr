package ru.vkr.rca.app.domain.evaluation;

import java.util.List;
import java.util.Locale;
import java.util.SortedMap;

import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;

/**
 * Автоматическая часть оценки запуска по карточке (docs/4.8, раздел 2): попал ли эталонный виновник
 * в топ-1 / топ-3 (AC@1, AC@3), совпала ли группа причины у первой гипотезы. Рекомендации и
 * «данные подтверждают вывод» оценивает инженер — здесь не считаются.
 */
public final class Evaluator {

    private static final int TOP = 3;
    private static final String SERVICE_SUFFIX = "service";

    private Evaluator() {
    }

    /**
     * @param answer null — ответа нет: промах
     * @param byStep номер шага → гипотезы после него: кривая по шагам S5; у однократных пусто
     */
    public static Evaluation evaluate(ScenarioCard card, Answer answer, SortedMap<Integer, List<Hypothesis>> byStep) {
        List<Hypothesis> hypotheses = answer == null ? List.of() : answer.hypotheses();
        List<String> truth = card.groundTruth() == null ? List.of() : card.groundTruth().culprits();
        String truthCause = card.groundTruth() == null ? null : card.groundTruth().causeGroup();
        String cause = hypotheses.isEmpty() ? null : hypotheses.getFirst().causeGroup();
        int rank = rank(hypotheses, truth);
        List<StepHit> curve = byStep.entrySet().stream().map(s -> {
            int stepRank = rank(s.getValue(), truth);
            return new StepHit(s.getKey(), hitAt(stepRank, 1), hitAt(stepRank, TOP));
        }).toList();
        return new Evaluation(card.id(), card.split(), truth, truthCause, hypotheses.stream().map(Hypothesis::service).toList(), cause,
                hitAt(rank, 1), hitAt(rank, TOP), rank == 0 ? null : rank,
                cause == null ? null : cause.equals(truthCause), curve.isEmpty() ? null : curve);
    }

    /** Место первого верного сервиса с 1; 0 — не назван. */
    private static int rank(List<Hypothesis> hypotheses, List<String> truth) {
        for (int i = 0; i < hypotheses.size(); i++) {
            if (matches(hypotheses.get(i).service(), truth)) {
                return i + 1;
            }
        }
        return 0;
    }

    private static boolean hitAt(int rank, int k) {
        return rank >= 1 && rank <= k;
    }

    /** Имя сервиса без регистра и разделителей: «product-catalog» = «productcatalog» = «ProductCatalogService». */
    private static boolean matches(String answer, List<String> truth) {
        String normalized = normalize(answer);
        return truth.stream().map(Evaluator::normalize).anyMatch(normalized::equals);
    }

    private static String normalize(String service) {
        String letters = service.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return letters.endsWith(SERVICE_SUFFIX) && letters.length() > SERVICE_SUFFIX.length()
                ? letters.substring(0, letters.length() - SERVICE_SUFFIX.length()) : letters;
    }
}
