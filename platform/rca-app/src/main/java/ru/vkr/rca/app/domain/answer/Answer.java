package ru.vkr.rca.app.domain.answer;

import java.util.List;

/**
 * Ответ H = (h1, h2, h3, missing), docs/4.2, раздел 5.
 *
 * @param missing каких данных не хватило
 */
public record Answer(List<Hypothesis> hypotheses, List<String> missing) {

    public Answer {
        hypotheses = hypotheses == null ? List.of() : List.copyOf(hypotheses);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }
}
