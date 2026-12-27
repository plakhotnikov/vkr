package ru.vkr.rca.app.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Гипотезы на каждом шаге (решение 30): к параметрам каждого инструмента добавляются два
 * обязательных поля — текущие гипотезы H_k и что проверяет вызов. Модель заполняет их по схеме
 * вместе с вызовом, платформа забирает их в протокол и до MCP-сервера не передаёт.
 */
final class StepTools {

    static final String HYPOTHESES = "hypotheses";
    static final String NEXT_CHECK = "next_check";

    private static final Map<String, Object> STR = Map.of("type", "string");
    private static final Map<String, Object> HYPOTHESES_SCHEMA = Map.of(
            "type", "array",
            "description", "Your current 1-3 hypotheses, most likely first",
            "items", Map.of("type", "object",
                    "required", List.of("service", "cause_group", "subtype", "evidence"),
                    "properties", Map.of(
                            "service", STR,
                            "cause_group", Map.of("type", "string", "enum", AnswerSchema.CAUSE_GROUPS),
                            "subtype", STR,
                            "evidence", Map.of("type", "array", "items", STR))));

    private StepTools() {
    }

    /** Инструменты MCP с полями шага. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> withStepFields(List<Map<String, Object>> tools) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> t : tools) {
            Map<String, Object> f = new LinkedHashMap<>((Map<String, Object>) t.get("function"));
            Map<String, Object> params = new LinkedHashMap<>((Map<String, Object>) f.get("parameters"));
            // Поля шага — первыми: сначала вывод из увиденного, затем запрос.
            Map<String, Object> props = new LinkedHashMap<>();
            props.put(HYPOTHESES, HYPOTHESES_SCHEMA);
            props.put(NEXT_CHECK, Map.of("type", "string", "description", "What this call checks and why"));
            props.putAll((Map<String, Object>) params.getOrDefault("properties", Map.of()));
            List<String> required = new ArrayList<>(List.of(HYPOTHESES, NEXT_CHECK));
            required.addAll((List<String>) params.getOrDefault("required", List.of()));
            params.put("properties", props);
            params.put("required", required);
            f.put("parameters", params);
            out.add(Map.of("type", "function", "function", f));
        }
        return out;
    }

    /** Гипотезы шага из аргументов вызова; аргументы очищаются до тех, что понимает инструмент. */
    static List<Map<String, Object>> takeHypotheses(Map<String, Object> args) {
        Object raw = args.remove(HYPOTHESES);
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> h && h.get("service") != null && out.size() < 3) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("service", String.valueOf(h.get("service")));
                    m.put("cause_group", h.get("cause_group") == null ? null : String.valueOf(h.get("cause_group")));
                    m.put("subtype", h.get("subtype") == null ? null : String.valueOf(h.get("subtype")));
                    m.put("evidence", h.get("evidence") instanceof List<?> e ? e.stream().map(String::valueOf).toList() : List.of());
                    out.add(m);
                }
            }
        }
        return out;
    }

    static String takeNextCheck(Map<String, Object> args) {
        Object o = args.remove(NEXT_CHECK);
        return o == null ? null : String.valueOf(o);
    }
}
