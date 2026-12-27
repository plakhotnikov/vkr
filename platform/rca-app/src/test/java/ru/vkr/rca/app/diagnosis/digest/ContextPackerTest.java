package ru.vkr.rca.app.diagnosis.digest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.app.domain.ranking.Signal;

class ContextPackerTest {

    /** Вес = длина строки в символах / 4 — грубо как токены. */
    private static ContextPacker.Packed pack(List<Signal> signals, List<String> order, long budget) {
        return ContextPacker.pack(signals, order, budget, text -> text.length() / 4);
    }

    @Test
    void guaranteesSuspectsThenUsesValuePerToken() {
        List<Signal> signals = List.of(new Signal("a", "log", 0.9, "x".repeat(400)), // тяжёлый
                new Signal("b", "metric", 0.8, "short"), new Signal("b", "metric", 0.8, "short two"), new Signal("c", "metric", 0.8, "short three"),
                new Signal("d", "metric", 0.2, "weak"));
        ContextPacker.Packed packed = pack(signals, List.of("a", "d"), 140);
        List<String> services = packed.lines().stream().map(l -> l.signal().service()).toList();
        assertThat(services.subList(0, 2)).containsExactly("a", "d"); // гарантия подозреваемым, в порядке ранга
        assertThat(services).contains("b", "c");
        assertThat(packed.lines().getFirst().id()).isEqualTo("S1");
        assertThat(packed.lines().getFirst().guaranteed()).isTrue();
        assertThat(packed.tokens()).isLessThanOrEqualTo(140);
        assertThat(packed.refTexts().get("S1")).startsWith("[S1] a log 0.90:");
    }

    @Test
    void reportsSuspectsWithoutRoomOrSignals() {
        ContextPacker.Packed packed = pack(List.of(new Signal("a", "log", 0.9, "x".repeat(400))), List.of("a", "z"), 10);
        assertThat(packed.lines()).isEmpty();
        assertThat(packed.suspectsWithoutSignal()).containsExactly("a", "z");
        assertThat(pack(List.of(), List.of(), 10).text()).isEmpty();
    }
}
