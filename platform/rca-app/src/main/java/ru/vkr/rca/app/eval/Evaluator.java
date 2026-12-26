package ru.vkr.rca.app.eval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import ru.vkr.rca.app.agent.RunProtocol;

/**
 * Автоматическая часть оценки запуска по карточке (docs/4.8, раздел 2): попал ли эталонный виновник
 * в топ-1 / топ-3 (AC@1, AC@3), совпала ли группа причины у первой гипотезы. Рекомендации и
 * «данные подтверждают вывод» оценивает инженер — здесь не считаются.
 *
 * <p>Составные поломки: {@code ground_truth.services: [...]} — засчитывается любой (решение 53).
 */
public final class Evaluator {

    private Evaluator() {
    }

    /** Оценка запуска; для S5 — ещё и кривая по шагам: попадание гипотез H_k после шага k (docs/4.8, раздел 7). */
    public static Map<String, Object> evaluate(Map<String, Object> card, RunProtocol p) {
        Map<String, Object> out = evaluate(card, p.answer);
        List<Map<String, Object>> curve = new ArrayList<>();
        for (Map<String, Object> step : p.steps) {
            if (step.get("hypotheses") instanceof List<?> h && !h.isEmpty()) {
                Map<String, Object> e = evaluate(card, Map.of("hypotheses", h));
                curve.add(Map.of("step", step.get("step"), "hit_at_1", e.get("hit_at_1"), "hit_at_3", e.get("hit_at_3")));
            }
        }
        if (!curve.isEmpty()) {
            out.put("by_step", curve);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> evaluate(Map<String, Object> card, Map<String, Object> answer) {
        Map<String, Object> gt = (Map<String, Object>) card.getOrDefault("ground_truth", Map.of());
        List<String> truth = new ArrayList<>();
        if (gt.get("services") instanceof List<?> l) {
            l.forEach(x -> truth.add(String.valueOf(x)));
        } else if (gt.get("service") != null) {
            truth.add(String.valueOf(gt.get("service")));
        }
        String cause = gt.get("cause_group") == null ? null : String.valueOf(gt.get("cause_group"));
        List<Map<String, Object>> hyps = answer == null ? List.of()
                : (List<Map<String, Object>>) answer.getOrDefault("hypotheses", List.of());
        List<String> top = hyps.stream().map(h -> String.valueOf(h.get("service"))).toList();
        int rank = 0;
        for (int i = 0; i < top.size(); i++) {
            if (matches(top.get(i), truth)) {
                rank = i + 1;
                break;
            }
        }
        Object c1 = hyps.isEmpty() ? null : hyps.getFirst().get("cause_group");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scenario", card.get("id"));
        out.put("split", card.get("split"));
        out.put("truth_services", truth);
        out.put("truth_cause", cause);
        out.put("answer_services", top);
        out.put("answer_cause_1", c1);
        out.put("hit_at_1", rank == 1);
        out.put("hit_at_3", rank >= 1 && rank <= 3);
        out.put("truth_rank", rank == 0 ? null : rank);
        // S1 причину не даёт: null, а не «мимо».
        out.put("cause_at_1", c1 == null ? null : cause != null && cause.equals(String.valueOf(c1)));
        return out;
    }

    /** Имя сервиса без регистра и разделителей: «product-catalog» = «productcatalog» = «ProductCatalogService». */
    static boolean matches(String answer, List<String> truth) {
        String a = norm(answer);
        return truth.stream().map(Evaluator::norm).anyMatch(a::equals);
    }

    static String norm(String s) {
        String x = s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return x.endsWith("service") && x.length() > 7 ? x.substring(0, x.length() - 7) : x;
    }
}
