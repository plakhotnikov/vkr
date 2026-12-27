package ru.vkr.rca.app.diagnosis.stepwise;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * «Топчется» (docs/4.4): K шагов подряд главная гипотеза та же и ни один из них не принёс нового
 * доказательства — непустого результата инструмента, где упомянут сервис гипотезы.
 */
final class StallDetector {

    /** @param topHypothesis сервис и группа причины; null — шаг без гипотез */
    private record Step(String topHypothesis, boolean newEvidence) {
    }

    private final int threshold;
    private final Deque<Step> recent = new ArrayDeque<>();

    StallDetector(int threshold) {
        this.threshold = threshold;
    }

    void step(String topHypothesis, boolean newEvidence) {
        recent.addLast(new Step(topHypothesis, newEvidence));
        if (recent.size() > threshold) {
            recent.removeFirst();
        }
    }

    boolean stalled() {
        if (recent.size() < threshold || recent.isEmpty()) {
            return false;
        }
        String top = recent.getFirst().topHypothesis();
        return top != null && recent.stream().allMatch(s -> Objects.equals(top, s.topHypothesis()) && !s.newEvidence());
    }
}
