package ru.vkr.rca.telemetry.signals;

import java.util.Arrays;

/**
 * Робастная статистика для балла странности (docs/4.2, раздел 4): медиана и MAD нормы B,
 * сдвиг окна W в «нормальных разбросах».
 *
 * <p>Уточнение к 4.2 (решение 59): W = [t0 − Δ_before, t_run] почти целиком — норма до инцидента
 * (15 мин до алерта + 2–3 мин поломки), медиана всего W аномалию не видит. Поэтому сравниваем с нормой
 * <b>хвост</b> окна: среди суффиксов W длиной не меньше {@code minPts} точек берём тот, чья медиана
 * дальше всего от нормы. Начало суффикса — «отклонение с момента t».
 */
public final class Robust {

    /** Направление, в котором сдвиг считается странным. */
    public enum Direction {
        UP, DOWN, BOTH;

        public static Direction of(String s) {
            return s == null ? BOTH : valueOf(s.trim().toUpperCase(java.util.Locale.ROOT));
        }
    }

    /**
     * @param baseMedian медиана нормы B
     * @param scale знаменатель z: max(1.4826·MAD_B, relFloor·|median_B|, absFloor)
     * @param windowMedian медиана выбранного хвоста W
     * @param z сдвиг в разбросах, со знаком
     * @param onset индекс первой точки хвоста в W (−1, если данных нет)
     */
    public record Shift(double baseMedian, double scale, double windowMedian, double z, int onset) {

        public static final Shift NONE = new Shift(Double.NaN, Double.NaN, Double.NaN, 0, -1);
    }

    private Robust() {
    }

    public static double median(double[] xs) {
        double[] v = Arrays.stream(xs).filter(Double::isFinite).sorted().toArray();
        if (v.length == 0) {
            return Double.NaN;
        }
        int n = v.length;
        return n % 2 == 1 ? v[n / 2] : (v[n / 2 - 1] + v[n / 2]) / 2;
    }

    /** MAD — медиана абсолютных отклонений от медианы. */
    public static double mad(double[] xs) {
        double m = median(xs);
        if (Double.isNaN(m)) {
            return Double.NaN;
        }
        return median(Arrays.stream(xs).filter(Double::isFinite).map(x -> Math.abs(x - m)).toArray());
    }

    /**
     * Самый странный хвост окна W относительно нормы B.
     *
     * @param relFloor нижняя граница разброса относительно уровня нормы (ровная метрика не даёт деления на ~0)
     * @param absFloor нижняя граница разброса в единицах метрики (ε из 4.2)
     */
    public static Shift shift(double[] base, double[] window, int minPts, double relFloor, double absFloor, Direction dir) {
        double mB = median(base);
        int n = window.length;
        if (Double.isNaN(mB) || n == 0) {
            return Shift.NONE;
        }
        double scale = Math.max(Math.max(1.4826 * mad(base), relFloor * Math.abs(mB)), absFloor);
        if (scale <= 0) {
            scale = 1e-9;
        }
        int min = Math.max(1, Math.min(minPts, n));
        Shift best = Shift.NONE;
        double bestKey = Double.NEGATIVE_INFINITY;
        for (int i = 0; i + min <= n; i++) {
            double mW = median(Arrays.copyOfRange(window, i, n));
            if (Double.isNaN(mW)) {
                continue;
            }
            double z = (mW - mB) / scale;
            double key = switch (dir) {
                case UP -> z;
                case DOWN -> -z;
                case BOTH -> Math.abs(z);
            };
            // При равенстве предпочитаем более длинный хвост: раньше начало, устойчивее медиана.
            if (key > bestKey + 1e-12) {
                bestKey = key;
                best = new Shift(mB, scale, mW, z, i);
            }
        }
        if (best.onset() < 0) {
            return best;
        }
        // Начало отклонения: первая точка хвоста, ушедшая от нормы хотя бы на половину сдвига.
        double half = mB + (best.windowMedian() - mB) / 2;
        boolean up = best.windowMedian() >= mB;
        for (int i = best.onset(); i < n; i++) {
            if (Double.isFinite(window[i]) && (up ? window[i] >= half : window[i] <= half)) {
                return new Shift(best.baseMedian(), best.scale(), best.windowMedian(), best.z(), i);
            }
        }
        return best;
    }

    /** Балл метрики: min(1, |z| / 2θ); при |z| = θ — 0.5. */
    public static double metricScore(double z, double theta) {
        return Math.min(1, Math.abs(z) / (2 * theta));
    }

    /** Балл роста «во сколько раз»: min(1, log2(r) / k); r ≤ 1 → 0. */
    public static double growthScore(double ratio, double k) {
        if (!(ratio > 1)) {
            return 0;
        }
        return Math.min(1, (Math.log(ratio) / Math.log(2)) / k);
    }

    /** Наибольшее среднее по суффиксам длиной не меньше {@code minLen}: «частота с момента t». */
    public static double[] maxSuffixMean(double[] xs, int minLen) {
        int n = xs.length;
        if (n == 0) {
            return new double[] {0, -1};
        }
        int min = Math.max(1, Math.min(minLen, n));
        double best = Double.NEGATIVE_INFINITY;
        int at = -1;
        double sum = 0;
        for (int i = n - 1; i >= 0; i--) {
            sum += xs[i];
            int len = n - i;
            if (len >= min) {
                double mean = sum / len;
                if (mean >= best) {
                    best = mean;
                    at = i;
                }
            }
        }
        return new double[] {best, at};
    }
}
