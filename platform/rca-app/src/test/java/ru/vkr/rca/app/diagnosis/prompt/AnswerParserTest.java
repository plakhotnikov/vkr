package ru.vkr.rca.app.diagnosis.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.RecommendationKind;

class AnswerParserTest {

    private final AnswerParser parser = new AnswerParser(JsonMapper.builder().build());

    @Test
    void readsHypothesesInOrder() {
        Answer answer = parser.parse("""
                {"hypotheses":[{"service":"payment","cause_group":"code_error","subtype":"x","explanation":"y","evidence":["S1",null],
                "recommendations":[{"kind":"fix","action":"rollback","evidence":[]}]},{"service":"cart"}],"missing":["traces"]}""");
        assertThat(answer.hypotheses()).extracting("service").containsExactly("payment", "cart");
        assertThat(answer.hypotheses().getFirst().evidence()).containsExactly("S1");
        assertThat(answer.hypotheses().getFirst().recommendations()).singleElement().extracting("kind").isEqualTo(RecommendationKind.FIX);
        assertThat(answer.missing()).containsExactly("traces");
    }

    /** Сообщение уходит клиенту: куска ответа модели в нём быть не должно. */
    @ParameterizedTest
    @ValueSource(strings = {"{\"hypotheses\":[{\"serv", "null", "", "[]", "{\"hypotheses\":[{\"explanation\":\"token-123\"}]}",
            "{\"hypotheses\":[{\"service\":\"a\",\"recommendations\":[{\"kind\":\"token-123\",\"action\":\"x\"}]}]}"})
    void brokenAnswerIsAFailedRunWithoutLeaks(String broken) {
        assertThatThrownBy(() -> parser.parse(broken)).isInstanceOf(DiagnosisException.class).hasMessage("ответ модели не соответствует схеме");
    }

    @Test
    void tokenizerCountsTokens() {
        assertThat(TokenEstimator.count("hello world")).isEqualTo(2);
    }
}
