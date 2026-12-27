package ru.vkr.rca.telemetry.signals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class SignalMathTest {

    @Test
    void medianAndMadIgnoreNaN() {
        assertThat(Robust.median(new double[] {3, 1, Double.NaN, 2})).isEqualTo(2);
        assertThat(Robust.median(new double[] {1, 2, 3, 4})).isEqualTo(2.5);
        assertThat(Robust.mad(new double[] {1, 1, 2, 2, 4, 6, 9})).isEqualTo(1);
    }

    /** Пример из 4.2: p95 в норме 120 ± 10 мс, в окне 480 → z ≈ 24 → балл 1. */
    @Test
    void latencyExampleFromFormalization() {
        double[] base = {110, 120, 130, 120, 115, 125, 120};
        double[] win = {120, 118, 122, 480, 470, 490};
        Robust.Shift s = Robust.shift(base, win, 3, 0, 1e-6, Robust.Direction.UP);
        assertThat(s.windowMedian()).isEqualTo(480);
        assertThat(s.onset()).isEqualTo(3);
        assertThat(s.z()).isGreaterThan(20);
        assertThat(Robust.metricScore(s.z(), 3)).isEqualTo(1);
    }

    /** Решение 59: аномалия в последних точках W видна, хотя медиана всего W — норма. */
    @Test
    void tailOfWindowCatchesShortAnomaly() {
        double[] base = new double[120];
        Arrays.fill(base, 0.0);
        double[] win = new double[35];
        Arrays.fill(win, 0.0);
        for (int i = 30; i < 35; i++) {
            win[i] = 0.5; // 50 % ошибок в последние 2.5 мин
        }
        assertThat(Robust.median(win)).isZero();
        Robust.Shift s = Robust.shift(base, win, 3, 0.25, 0.01, Robust.Direction.UP);
        assertThat(s.windowMedian()).isEqualTo(0.5);
        assertThat(s.onset()).isEqualTo(30);
        assertThat(s.z()).isEqualTo(50, within(1e-9));
    }

    @Test
    void floorsPreventDivisionByFlatBaseline() {
        double[] base = {100, 100, 100, 100};
        double[] win = {104, 104, 104};
        Robust.Shift s = Robust.shift(base, win, 3, 0.25, 0.05, Robust.Direction.BOTH);
        assertThat(s.scale()).isEqualTo(25); // 0.25 · 100
        assertThat(Math.abs(s.z())).isLessThan(3); // +4 % — не странно
    }

    @Test
    void directionFiltersDrops() {
        double[] base = {10, 11, 10, 9, 10};
        double[] win = {10, 1, 1, 1};
        assertThat(Robust.shift(base, win, 3, 0, 0.1, Robust.Direction.DOWN).z()).isLessThan(-3);
        assertThat(Robust.shift(base, win, 3, 0, 0.1, Robust.Direction.UP).z()).isLessThanOrEqualTo(0.0);
    }

    @Test
    void growthScoreUsesLog2OverK() {
        assertThat(Robust.growthScore(8, 3)).isEqualTo(1, within(1e-9));
        assertThat(Robust.growthScore(2, 3)).isEqualTo(1.0 / 3, within(1e-9));
        assertThat(Robust.growthScore(0.5, 3)).isZero();
    }

    @Test
    void maxSuffixMeanFindsOnset() {
        double[] r = Robust.maxSuffixMean(new double[] {1, 1, 1, 1, 9, 10, 11}, 3);
        assertThat(r[0]).isEqualTo(10);
        assertThat(r[1]).isEqualTo(4);
    }

    @Test
    void drainGroupsVariableParts() {
        Drain d = new Drain(0.5);
        d.add("[warn] Timeout to 10.0.0.5:8080 after 1500ms", "B", 0);
        d.add("[warn] Timeout to 10.0.0.7:8080 after 2100ms", "W", 1);
        d.add("[error] failed to charge card: invalid token 4bf92f3577b34da6a3ce929d0e0e4736", "W", 2);
        d.add("[error] failed to charge card: invalid token 00f067aa0ba902b700f067aa0ba902b7", "W", 3);
        assertThat(d.templates()).hasSize(2);
        Drain.Template timeout = d.templates().getFirst();
        assertThat(timeout.text()).isEqualTo("warn Timeout to <*> after <*>");
        assertThat(timeout.count("B")).isEqualTo(1);
        assertThat(timeout.count("W")).isEqualTo(1);
        Drain.Template charge = d.templates().get(1);
        assertThat(charge.text()).isEqualTo("error failed to charge card: invalid token <*>");
        assertThat(charge.count("W")).isEqualTo(2);
        assertThat(charge.anchor()).isEqualTo("invalid"); // самый длинный постоянный, уровень не в счёт
    }

    @Test
    void drainKeepsDifferentMessagesApart() {
        Drain d = new Drain(0.5);
        d.add("[error] product not found", "W", 0);
        d.add("[error] connection refused", "W", 0);
        assertThat(d.templates()).hasSize(2);
    }

    @Test
    void formatsValuesForSummaries() {
        assertThat(SignalExtractor.fmt(0.001, "ratio")).isEqualTo("0.1%");
        assertThat(SignalExtractor.fmt(0.34, "ratio")).isEqualTo("34%");
        assertThat(SignalExtractor.fmt(480, "ms")).isEqualTo("480 ms");
        assertThat(SignalExtractor.fmt(2500, "ms")).isEqualTo("2.50 s");
        assertThat(SignalExtractor.fmt(209715200, "bytes")).isEqualTo("200 MiB");
    }
}
