package ru.vkr.rca.app.domain.answer;

import java.util.List;
import java.util.stream.Stream;

/**
 * Гипотеза h = (сервис, причина, объяснение, доказательства, рекомендации).
 *
 * @param id только у сохранённой: по нему ставится оценка инженера
 * @param causeGroup код {@link CauseGroup}; null — S1 причину не даёт. Строка, а не enum: гипотезы
 *        промежуточных шагов модель пишет без строгой схемы
 * @param recommendations null — гипотеза промежуточного шага
 */
public record Hypothesis(Long id, String service, String causeGroup, String subtype, String explanation, List<String> evidence,
        List<Recommendation> recommendations) {

    public Hypothesis {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /** Гипотеза промежуточного шага: без объяснения и рекомендаций. */
    public static Hypothesis ofStep(String service, String causeGroup, String subtype, List<String> evidence) {
        return new Hypothesis(null, service, causeGroup, subtype, null, evidence, null);
    }

    /** Все ссылки по порядку: самой гипотезы, затем её рекомендаций. */
    public List<String> references() {
        if (recommendations == null) {
            return evidence;
        }
        return Stream.concat(evidence.stream(), recommendations.stream().flatMap(r -> r.evidence().stream())).toList();
    }
}
