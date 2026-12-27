package ru.vkr.rca.app.oneshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * Упаковка сигналов в лимит (docs/4.4, раздел 2) — задача о рюкзаке, жадное приближение:
 * <ol>
 * <li>каждому подозреваемому — его лучший сигнал (гарантия);</li>
 * <li>остальные — по убыванию «польза ÷ вес» = score ÷ токены строки; не влез — пробуем следующий;</li>
 * <li>группировка по сервисам: сначала подозреваемые в порядке ранга, затем прочие.</li>
 * </ol>
 * Номера S1, S2, … присваиваются после отбора — модель ссылается на них в доказательствах.
 */
public final class ContextPacker {

    /** Строка контекста: номер, сигнал, вес в токенах. */
    public record Line(String id, SignalItem signal, long tokens, boolean guaranteed) {

        public String text() {
            return render(id, signal);
        }
    }

    /**
     * @param refTexts номер → текст строки (для проверки ссылок уровней 1–2)
     * @param suspectsWithoutSignal подозреваемые, чей лучший сигнал не влез (или сигналов нет)
     */
    public record Packed(List<Line> lines, String text, Map<String, String> refTexts, long tokens, long budget, int considered,
            List<String> suspectsWithoutSignal) {
    }

    private ContextPacker() {
    }

    static String render(String id, SignalItem s) {
        return String.format(Locale.ROOT, "[%s] %s %s %.2f: %s", id, s.service(), s.type(), s.score(), s.summary());
    }

    public static Packed pack(List<SignalItem> signals, List<String> suspects, long budget, ToLongFunction<String> tokens) {
        Map<SignalItem, Long> w = new IdentityHashMap<>();
        for (SignalItem s : signals) {
            w.put(s, tokens.applyAsLong(render("S00", s) + "\n"));
        }
        List<SignalItem> chosen = new ArrayList<>();
        Map<SignalItem, Boolean> guaranteed = new IdentityHashMap<>();
        long used = 0;
        List<String> without = new ArrayList<>();
        // 1. Гарантия: лучший сигнал каждого подозреваемого.
        for (String v : suspects) {
            SignalItem best = signals.stream().filter(s -> s.service().equals(v))
                    .max(Comparator.comparingDouble(SignalItem::score).thenComparing(s -> -w.get(s))).orElse(null);
            if (best != null && used + w.get(best) <= budget) {
                chosen.add(best);
                guaranteed.put(best, true);
                used += w.get(best);
            } else {
                without.add(v);
            }
        }
        // 2. Остальные — по убыванию польза/вес.
        List<SignalItem> rest = new ArrayList<>(signals);
        rest.removeIf(s -> guaranteed.containsKey(s) || s.score() <= 0);
        rest.sort(Comparator.comparingDouble((SignalItem s) -> s.score() / Math.max(1, w.get(s))).reversed()
                .thenComparing(Comparator.comparingDouble(SignalItem::score).reversed()));
        for (SignalItem s : rest) {
            if (used + w.get(s) <= budget) {
                chosen.add(s);
                used += w.get(s);
            }
        }
        // 3. Группировка: подозреваемые по рангу, затем прочие сервисы по лучшему баллу.
        Map<String, Integer> order = new HashMap<>();
        for (int i = 0; i < suspects.size(); i++) {
            order.put(suspects.get(i), i);
        }
        Map<String, Double> best = new HashMap<>();
        chosen.forEach(s -> best.merge(s.service(), s.score(), Math::max));
        chosen.sort(Comparator.comparingInt((SignalItem s) -> order.getOrDefault(s.service(), Integer.MAX_VALUE))
                .thenComparing(s -> -best.get(s.service()))
                .thenComparing(SignalItem::service)
                .thenComparing(Comparator.comparingDouble(SignalItem::score).reversed())
                .thenComparing(SignalItem::type));
        List<Line> lines = new ArrayList<>();
        Map<String, String> refs = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        for (SignalItem s : chosen) {
            String id = "S" + (lines.size() + 1);
            Line l = new Line(id, s, w.get(s), guaranteed.containsKey(s));
            lines.add(l);
            refs.put(id, l.text());
            text.append(l.text()).append('\n');
        }
        return new Packed(lines, text.toString(), refs, used, budget, signals.size(), without);
    }
}
