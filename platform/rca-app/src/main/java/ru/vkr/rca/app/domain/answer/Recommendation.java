package ru.vkr.rca.app.domain.answer;

import java.util.List;

public record Recommendation(RecommendationKind kind, String action, List<String> evidence) {

    public Recommendation {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
