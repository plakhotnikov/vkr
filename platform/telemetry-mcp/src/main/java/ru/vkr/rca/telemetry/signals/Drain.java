package ru.vkr.rca.telemetry.signals;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Группировка строк логов в шаблоны — упрощённый Drain (He et al., 2017), docs/4.2 раздел 4.
 *
 * <p>Как в Drain: (1) переменные части маскируются регулярками (числа, hex, UUID, IP); (2) строки
 * делятся на группы по длине в токенах и первому токену — это «дерево фиксированной глубины»;
 * (3) внутри группы строка присоединяется к шаблону с наибольшей долей совпавших токенов, если доля
 * не ниже порога; несовпавшие позиции шаблона становятся {@code <*>}.
 */
public final class Drain {

    public static final String WILDCARD = "<*>";
    private static final Pattern SPLIT = Pattern.compile("[\\s,;=(){}\\[\\]\"]+");
    private static final List<Pattern> MASKS = List.of(
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
            Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b"),
            Pattern.compile("\\b(0x)?[0-9a-fA-F]{12,}\\b"),
            Pattern.compile("\\b(?=[A-Z0-9]*\\d)[A-Z0-9]{10}\\b"), // id товаров демо: OLJCESPC7Z
            Pattern.compile("(?<![A-Za-z])-?\\d+([.,]\\d+)?(ms|s|m|h|%|MB|Mi|KB|B)?\\b"));
    private static final int MAX_TOKENS = 48;

    /** Шаблон: токены и счётчики строк по меткам (например, «W» и «B»), плюс пример строки. */
    public static final class Template {
        final List<String> tokens;
        final Map<String, Integer> counts = new LinkedHashMap<>();
        final Map<String, List<Long>> times = new HashMap<>();
        String example;

        Template(List<String> tokens, String example) {
            this.tokens = new ArrayList<>(tokens);
            this.example = example;
        }

        public String text() {
            return String.join(" ", tokens);
        }

        public int count(String tag) {
            return counts.getOrDefault(tag, 0);
        }

        /** Время строк с меткой (эпоха, мс) — для частоты по минутам. */
        public List<Long> times(String tag) {
            return times.getOrDefault(tag, List.of());
        }

        public String example() {
            return example;
        }

        /**
         * Самый длинный постоянный токен, кроме первого (там уровень) — для запроса-первоисточника ρ
         * ({@code |= "..."}).
         */
        public String anchor() {
            String best = "";
            for (int i = 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (!t.equals(WILDCARD) && t.length() > best.length()) {
                    best = t;
                }
            }
            return best;
        }
    }

    private final double similarity;
    private final Map<String, List<Template>> groups = new HashMap<>();
    private final List<Template> all = new ArrayList<>();

    public Drain(double similarity) {
        this.similarity = similarity;
    }

    public List<Template> templates() {
        return all;
    }

    static List<String> tokenize(String line) {
        String masked = line;
        for (Pattern p : MASKS) {
            masked = p.matcher(masked).replaceAll(WILDCARD);
        }
        List<String> out = new ArrayList<>();
        for (String t : SPLIT.split(masked.strip())) {
            if (!t.isEmpty()) {
                out.add(t.contains(WILDCARD) && !t.equals(WILDCARD) && t.replace(WILDCARD, "").length() <= 2 ? WILDCARD : t);
            }
            if (out.size() >= MAX_TOKENS) {
                break;
            }
        }
        return out;
    }

    public Template add(String line, String tag, long epochMs) {
        List<String> tokens = tokenize(line);
        String first = tokens.isEmpty() ? "" : tokens.getFirst();
        String key = tokens.size() + "|" + (first.chars().anyMatch(Character::isDigit) ? WILDCARD : first);
        List<Template> group = groups.computeIfAbsent(key, k -> new ArrayList<>());
        Template best = null;
        double bestSim = -1;
        for (Template t : group) {
            double sim = sim(t.tokens, tokens);
            if (sim > bestSim) {
                bestSim = sim;
                best = t;
            }
        }
        if (best == null || bestSim < similarity) {
            best = new Template(tokens, line);
            group.add(best);
            all.add(best);
        } else {
            for (int i = 0; i < tokens.size(); i++) {
                if (!best.tokens.get(i).equals(tokens.get(i))) {
                    best.tokens.set(i, WILDCARD);
                }
            }
        }
        best.counts.merge(tag, 1, Integer::sum);
        best.times.computeIfAbsent(tag, k -> new ArrayList<>()).add(epochMs);
        if ("W".equals(tag) && best.count("W") == 1) {
            best.example = line; // пример — из окна инцидента
        }
        return best;
    }

    /** Доля совпавших позиций; позиции-переменные шаблона не засчитываются (как simSeq в Drain). */
    static double sim(List<String> template, List<String> tokens) {
        if (template.size() != tokens.size() || tokens.isEmpty()) {
            return tokens.isEmpty() && template.isEmpty() ? 1 : 0;
        }
        int same = 0;
        for (int i = 0; i < tokens.size(); i++) {
            if (template.get(i).equals(tokens.get(i))) {
                same++;
            }
        }
        return (double) same / tokens.size();
    }
}
