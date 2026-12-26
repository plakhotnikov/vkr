package ru.vkr.rca.app.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Проверка ссылок, уровни 1–2 (docs/4.4, раздел 4): ссылка существует; ссылка по теме — в запросе
 * или результате вызова встречается названный сервис. Гипотезы не выкидываем и не переставляем.
 */
public final class RefChecker {

    private RefChecker() {
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> check(Map<String, Object> answer, Map<String, String> callTexts) {
        List<Map<String, Object>> marks = new ArrayList<>();
        List<Map<String, Object>> hyps = (List<Map<String, Object>>) answer.getOrDefault("hypotheses", List.of());
        int i = 0;
        for (Map<String, Object> h : hyps) {
            i++;
            List<String> refs = new ArrayList<>((List<String>) h.getOrDefault("evidence", List.of()));
            for (Map<String, Object> rec : (List<Map<String, Object>>) h.getOrDefault("recommendations", List.of())) {
                refs.addAll((List<String>) rec.getOrDefault("evidence", List.of()));
            }
            String service = String.valueOf(h.get("service"));
            int exist = 0, onTopic = 0;
            Set<String> unknown = new TreeSet<>();
            List<Map<String, Object>> items = new ArrayList<>();
            for (String r : refs) {
                String text = callTexts.get(normalize(r));
                boolean topic = text != null && mentions(text, service);
                items.add(Map.of("ref", r, "exists", text != null, "on_topic", topic));
                if (text == null) {
                    unknown.add(r);
                    continue;
                }
                exist++;
                if (topic) {
                    onTopic++;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("hypothesis", i);
            m.put("refs", refs.size());
            m.put("exist", exist);
            m.put("on_topic", onTopic);
            m.put("unknown", List.copyOf(unknown));
            m.put("items", items); // по порядку: ссылки гипотезы, затем её рекомендаций
            marks.add(m);
        }
        return marks;
    }

    /** «[R1]» и «R1» — одна ссылка: в тексте запроса номера стоят в скобках. */
    private static String normalize(String ref) {
        return ref == null ? "" : ref.replaceAll("[\\[\\]\\s]", "");
    }

    /** Имя сервиса как отдельное слово: «cart» не совпадает с «valkey-cart». */
    public static boolean mentions(String text, String service) {
        int from = 0;
        while (true) {
            int idx = text.indexOf(service, from);
            if (idx < 0) {
                return false;
            }
            boolean left = idx == 0 || !isNameChar(text.charAt(idx - 1));
            int end = idx + service.length();
            boolean right = end >= text.length() || !isNameChar(text.charAt(end));
            if (left && right) {
                return true;
            }
            from = idx + 1;
        }
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.';
    }
}
