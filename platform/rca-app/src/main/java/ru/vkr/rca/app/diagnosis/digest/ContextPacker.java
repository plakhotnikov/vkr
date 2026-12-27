package ru.vkr.rca.app.diagnosis.digest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.ToLongFunction;

import ru.vkr.rca.app.domain.ranking.Signal;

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
    public record Line(String id, Signal signal, long tokens, boolean guaranteed) {

        public String text() {
            return render(id, signal);
        }
    }

    /**
     * @param refTexts номер → текст строки (для проверки ссылок уровней 1–2)
     * @param suspectsWithoutSignal подозреваемые, чей лучший сигнал не влез (или сигналов нет)
     */
    public record Packed(List<Line> lines, String text, Map<String, String> refTexts, long tokens, List<String> suspectsWithoutSignal) {
    }

    private ContextPacker() {
    }

    private static String render(String id, Signal signal) {
        return String.format(Locale.ROOT, "[%s] %s %s %.2f: %s", id, signal.service(), signal.type(), signal.score(), signal.summary());
    }

    /** @param suspects подозреваемые в порядке ранга. @param tokens вес строки */
    public static Packed pack(List<Signal> signals, List<String> suspects, long budget, ToLongFunction<String> tokens) {
        Map<Signal, Long> weights = new IdentityHashMap<>();
        signals.forEach(signal -> weights.put(signal, tokens.applyAsLong(render("S00", signal) + "\n")));
        List<Signal> chosen = new ArrayList<>();
        Set<Signal> guaranteed = Collections.newSetFromMap(new IdentityHashMap<>());
        List<String> withoutSignal = new ArrayList<>();
        long used = 0;
        // 1. Гарантия: лучший сигнал каждого подозреваемого.
        for (String suspect : suspects) {
            Signal best = signals.stream().filter(s -> s.service().equals(suspect))
                    .max(Comparator.comparingDouble(Signal::score).thenComparing(s -> -weights.get(s))).orElse(null);
            if (best != null && used + weights.get(best) <= budget) {
                chosen.add(best);
                guaranteed.add(best);
                used += weights.get(best);
            } else {
                withoutSignal.add(suspect);
            }
        }
        // 2. Остальные — по убыванию польза/вес.
        List<Signal> others = new ArrayList<>(signals);
        others.removeIf(s -> guaranteed.contains(s) || s.score() <= 0);
        others.sort(Comparator.comparingDouble((Signal s) -> s.score() / Math.max(1, weights.get(s))).reversed()
                .thenComparing(Comparator.comparingDouble(Signal::score).reversed()));
        for (Signal signal : others) {
            if (used + weights.get(signal) <= budget) {
                chosen.add(signal);
                used += weights.get(signal);
            }
        }
        sortByService(chosen, suspects);
        List<Line> lines = new ArrayList<>();
        Map<String, String> refTexts = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        for (Signal signal : chosen) {
            Line line = new Line("S" + (lines.size() + 1), signal, weights.get(signal), guaranteed.contains(signal));
            lines.add(line);
            refTexts.put(line.id(), line.text());
            text.append(line.text()).append('\n');
        }
        return new Packed(lines, text.toString(), refTexts, used, withoutSignal);
    }

    /** 3. Группировка: подозреваемые по рангу, затем прочие сервисы по лучшему баллу. */
    private static void sortByService(List<Signal> chosen, List<String> suspects) {
        Map<String, Integer> order = new HashMap<>();
        suspects.forEach(suspect -> order.put(suspect, order.size()));
        Map<String, Double> best = new HashMap<>();
        chosen.forEach(s -> best.merge(s.service(), s.score(), Math::max));
        chosen.sort(Comparator.comparingInt((Signal s) -> order.getOrDefault(s.service(), Integer.MAX_VALUE))
                .thenComparing(s -> -best.get(s.service()))
                .thenComparing(Signal::service)
                .thenComparing(Comparator.comparingDouble(Signal::score).reversed())
                .thenComparing(Signal::type));
    }
}
