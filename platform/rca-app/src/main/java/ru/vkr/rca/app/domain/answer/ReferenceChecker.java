package ru.vkr.rca.app.domain.answer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Проверка ссылок, уровни 1–2 (docs/4.4, раздел 4): ссылка существует; ссылка по теме — в запросе
 * или результате вызова встречается названный сервис. Гипотезы не выкидываем и не переставляем.
 */
public final class ReferenceChecker {

    private ReferenceChecker() {
    }

    /** @param texts номер сигнала или вызова → его текст */
    public static List<ReferenceCheck> check(Answer answer, Map<String, String> texts) {
        List<ReferenceCheck> checks = new ArrayList<>();
        for (Hypothesis h : answer.hypotheses()) {
            List<ReferenceMark> marks = h.references().stream().map(ref -> mark(ref, h.service(), texts)).toList();
            checks.add(new ReferenceCheck(checks.size() + 1, marks.size(), (int) marks.stream().filter(ReferenceMark::exists).count(),
                    (int) marks.stream().filter(ReferenceMark::onTopic).count(),
                    marks.stream().filter(m -> !m.exists()).map(ReferenceMark::ref).distinct().sorted().toList(), marks));
        }
        return checks;
    }

    private static ReferenceMark mark(String ref, String service, Map<String, String> texts) {
        String text = texts.get(normalize(ref));
        return new ReferenceMark(ref, text != null, text != null && mentions(text, service));
    }

    /** «[R1]» и «R1» — одна ссылка: в тексте запроса номера стоят в скобках. */
    private static String normalize(String ref) {
        return ref.replaceAll("[\\[\\]\\s]", "");
    }

    /** Имя сервиса как отдельное слово: «cart» не совпадает с «valkey-cart». */
    public static boolean mentions(String text, String service) {
        if (service == null || service.isBlank()) {
            return false; // пустая строка «встречается» в любом тексте, и поиск бы не кончился
        }
        int from = 0;
        while (true) {
            int start = text.indexOf(service, from);
            if (start < 0) {
                return false;
            }
            int end = start + service.length();
            if ((start == 0 || !isNameChar(text.charAt(start - 1))) && (end >= text.length() || !isNameChar(text.charAt(end)))) {
                return true;
            }
            from = start + 1;
        }
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.';
    }
}
