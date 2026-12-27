package ru.vkr.rca.app.domain.answer;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** check — проверить, fix — исправить. */
public enum RecommendationKind {
    CHECK, FIX;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static List<String> codes() {
        return Arrays.stream(values()).map(RecommendationKind::code).toList();
    }

    public static RecommendationKind of(String code) {
        return Arrays.stream(values()).filter(k -> k.code().equals(code)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("нет вида рекомендации " + code));
    }
}
