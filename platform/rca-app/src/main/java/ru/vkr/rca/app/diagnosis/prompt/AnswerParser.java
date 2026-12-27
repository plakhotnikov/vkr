package ru.vkr.rca.app.diagnosis.prompt;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.answer.Recommendation;
import ru.vkr.rca.app.domain.answer.RecommendationKind;
import ru.vkr.rca.app.domain.run.RunErrorCode;

/** Разбор ответа модели по схеме {@link AnswerSchema#ANSWER}. Нарушение схемы — неудачный запуск без повтора (решение 25). */
@Component
public class AnswerParser {

    private record AnswerJson(List<HypothesisJson> hypotheses, List<String> missing) {
    }

    private record HypothesisJson(String service, @JsonProperty("cause_group") String causeGroup, String subtype, String explanation,
            List<String> evidence, List<RecommendationJson> recommendations) {

        Hypothesis toDomain() {
            if (service == null) {
                throw new IllegalArgumentException("гипотеза без сервиса");
            }
            return new Hypothesis(null, service, causeGroup, subtype, explanation, withoutNulls(evidence),
                    withoutNulls(recommendations).stream().map(RecommendationJson::toDomain).toList());
        }
    }

    private record RecommendationJson(String kind, String action, List<String> evidence) {

        Recommendation toDomain() {
            if (action == null) {
                throw new IllegalArgumentException("рекомендация без действия");
            }
            return new Recommendation(RecommendationKind.of(kind), action, withoutNulls(evidence));
        }
    }

    private final JsonMapper json;

    public AnswerParser(JsonMapper json) {
        this.json = json;
    }

    /** @throws DiagnosisException ответ не по схеме */
    public Answer parse(String answer) {
        try {
            AnswerJson parsed = json.readValue(answer, AnswerJson.class);
            if (parsed == null) {
                throw new IllegalArgumentException("пустой ответ");
            }
            return new Answer(withoutNulls(parsed.hypotheses()).stream().map(HypothesisJson::toDomain).toList(), withoutNulls(parsed.missing()));
        } catch (JacksonException | IllegalArgumentException e) {
            throw new DiagnosisException(RunErrorCode.LLM_BAD_ANSWER, "ответ модели не соответствует схеме", e);
        }
    }

    private static <T> List<T> withoutNulls(List<T> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).toList();
    }
}
