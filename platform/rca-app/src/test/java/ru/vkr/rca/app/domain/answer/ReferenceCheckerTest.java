package ru.vkr.rca.app.domain.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ReferenceCheckerTest {

    private static Answer answer(String service, List<String> evidence, Recommendation... recommendations) {
        return new Answer(List.of(new Hypothesis(null, service, "other", "s", "e", evidence, List.of(recommendations))), List.of());
    }

    @Test
    void marksExistenceAndTopicWithoutDroppingHypotheses() {
        Answer answer = answer("cart", List.of("R1", "R2", "R9"), new Recommendation(RecommendationKind.CHECK, "logs", List.of("R1")));
        ReferenceCheck check = ReferenceChecker.check(answer, Map.of("R1", "{\"svc\":\"cart\"}", "R2", "{\"svc\":\"valkey-cart\"}")).getFirst();
        assertThat(check).extracting(ReferenceCheck::hypothesis, ReferenceCheck::refs, ReferenceCheck::exist, ReferenceCheck::onTopic)
                .containsExactly(1, 4, 3, 2);
        assertThat(check.unknown()).containsExactly("R9");
        assertThat(check.items()).extracting(ReferenceMark::ref).containsExactly("R1", "R2", "R9", "R1");
    }

    /** Модель иногда пишет ссылку так, как видит её в тексте: «[R1]» (прогон kafka 26.12). */
    @Test
    void referencesInBracketsAreTheSameReferences() {
        ReferenceCheck check = ReferenceChecker.check(answer("cart", List.of("[R1]", " R1 ", "[R9]")), Map.of("R1", "cart")).getFirst();
        assertThat(check).extracting(ReferenceCheck::refs, ReferenceCheck::exist, ReferenceCheck::onTopic).containsExactly(3, 2, 2);
    }

    /** Пустая строка находится в любом тексте: раньше поиск на ней не заканчивался. */
    @Test
    void emptyServiceNameIsNotMentionedAnywhere() {
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThat(ReferenceChecker.mentions("payment", "")).isFalse();
            assertThat(ReferenceChecker.check(answer("", List.of("R1")), Map.of("R1", "payment")).getFirst().onTopic()).isZero();
        });
    }
}
