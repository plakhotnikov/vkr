package ru.vkr.rca.app.domain.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;

class EvaluatorTest {

    private static final ScenarioCard PAYMENT = card(new ScenarioCard.GroundTruth("payment", null, "code_error", null, null));

    private static ScenarioCard card(ScenarioCard.GroundTruth truth) {
        return new ScenarioCard("card", "train", null, truth, null, null);
    }

    private static Hypothesis hypothesis(String service, String cause) {
        return Hypothesis.ofStep(service, cause, null, List.of());
    }

    @Test
    void countsHitsAndCauseOfTheFirstHypothesis() {
        Answer answer = new Answer(List.of(hypothesis("checkout", "dependency_failure"), hypothesis("PaymentService", "code_error")), null);
        Evaluation evaluation = Evaluator.evaluate(PAYMENT, answer, new TreeMap<>());
        assertThat(evaluation).extracting(Evaluation::hitAt1, Evaluation::hitAt3, Evaluation::truthRank, Evaluation::causeAt1, Evaluation::byStep)
                .containsExactly(false, true, 2, false, null);
    }

    @Test
    void anyCulpritOfACompositeFaultCounts() {
        ScenarioCard kafka = card(new ScenarioCard.GroundTruth(null, List.of("kafka", "fraud-detection"), "messaging", null, null));
        Evaluation evaluation = Evaluator.evaluate(kafka, new Answer(List.of(hypothesis("fraud-detection", null)), null), new TreeMap<>());
        assertThat(evaluation.hitAt1()).isTrue();
        assertThat(evaluation.causeAt1()).isNull();
    }

    @Test
    void missingAnswerIsAMissAndStepsGiveACurve() {
        TreeMap<Integer, List<Hypothesis>> steps = new TreeMap<>();
        steps.put(2, List.of(hypothesis("payment", "other")));
        steps.put(1, List.of(hypothesis("cart", "other"), hypothesis("payment", "other")));
        Evaluation evaluation = Evaluator.evaluate(PAYMENT, null, steps);
        assertThat(evaluation.hitAt3()).isFalse();
        assertThat(evaluation.byStep()).containsExactly(new StepHit(1, false, true), new StepHit(2, true, true));
    }
}
