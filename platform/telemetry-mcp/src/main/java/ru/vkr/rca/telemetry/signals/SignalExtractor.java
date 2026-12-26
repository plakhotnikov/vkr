package ru.vkr.rca.telemetry.signals;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.K8sEvent;
import ru.vkr.rca.telemetry.model.LogRecord;
import ru.vkr.rca.telemetry.model.MetricSeries;
import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;
import ru.vkr.rca.telemetry.provider.ClusterProvider;
import ru.vkr.rca.telemetry.provider.LogsProvider;
import ru.vkr.rca.telemetry.provider.MetricsProvider;
import ru.vkr.rca.telemetry.provider.TracesProvider;
import ru.vkr.rca.telemetry.tools.SourceGate;

/**
 * Фильтрация: сырые данные за W и B → сигналы (docs/4.2, раздел 4). Одинакова для всех стратегий,
 * лимитов не знает. Четыре источника считаются параллельно; сбой источника не роняет остальные —
 * он попадает в {@code sources[...].error} (п. 4.7 «недоступный источник»).
 */
@Component
public class SignalExtractor {

    private static final Logger log = LoggerFactory.getLogger(SignalExtractor.class);
    static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);

    private final MetricsProvider metrics;
    private final LogsProvider logs;
    private final TracesProvider traces;
    private final ClusterProvider cluster;
    private final SignalProperties props;
    private final TelemetryProperties telemetry;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Report> cache = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Report> e) {
            return size() > 16;
        }
    });

    public SignalExtractor(MetricsProvider metrics, LogsProvider logs, TracesProvider traces, ClusterProvider cluster,
            SignalProperties props, TelemetryProperties telemetry) {
        this.metrics = metrics;
        this.logs = logs;
        this.traces = traces;
        this.cluster = cluster;
        this.props = props;
        this.telemetry = telemetry;
    }

    /** Результат фильтрации за окно: сигналы по убыванию балла и отчёт по источникам. */
    public record Report(Instant windowStart, Instant windowEnd, Instant baselineStart, Instant baselineEnd, List<Signal> signals,
            Map<String, Map<String, Object>> sources, double seconds, SignalProperties settings) {
    }

    /** Окна фиксированы — результат кэшируется: повторы и шаги агента видят те же сигналы. */
    public Report extract(Instant wStart, Instant wEnd, Instant bStart) {
        return extract(wStart, wEnd, bStart, SourceGate.OPEN);
    }

    /** @param gate условие запуска: какие источники считать недоступными (п. 4.7) */
    public Report extract(Instant wStart, Instant wEnd, Instant bStart, SourceGate gate) {
        String key = wStart + "|" + wEnd + "|" + bStart + "|" + gate.key();
        Report cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Report r = compute(wStart, wEnd, bStart, gate);
        // Неполный результат настоящего отказа не кэшируем: источник может вернуться к следующему запуску.
        if (r.sources().values().stream().allMatch(i -> Boolean.TRUE.equals(i.get("ok"))) || !gate.disabled().isEmpty()) {
            cache.put(key, r);
        }
        return r;
    }

    private Report compute(Instant wStart, Instant wEnd, Instant bStart, SourceGate gate) {
        long t0 = System.nanoTime();
        Win w = new Win(wStart, wEnd, bStart, wStart);
        Map<String, Future<List<Signal>>> jobs = new LinkedHashMap<>();
        jobs.put("metrics", pool.submit(() -> metricSignals(w, gate)));
        jobs.put("spans", pool.submit(() -> {
            gate.require(SourceGate.METRICS);
            gate.require(SourceGate.TRACES);
            return spanSignals(w);
        }));
        jobs.put("logs", pool.submit(() -> {
            gate.require(SourceGate.LOGS);
            return logSignals(w);
        }));
        jobs.put("k8s", pool.submit(() -> {
            gate.require(SourceGate.K8S);
            return k8sSignals(w);
        }));
        List<Signal> all = new ArrayList<>();
        Map<String, Map<String, Object>> sources = new LinkedHashMap<>();
        jobs.forEach((name, f) -> {
            long s0 = System.nanoTime();
            Map<String, Object> info = new LinkedHashMap<>();
            try {
                List<Signal> got = f.get();
                all.addAll(got);
                info.put("ok", true);
                info.put("signals", got.size());
            } catch (Exception e) {
                Throwable c = e.getCause() == null ? e : e.getCause();
                info.put("ok", false);
                info.put("error", c.getClass().getSimpleName() + ": " + c.getMessage());
                log.warn("signals {} failed: {}", name, c.toString());
            }
            info.put("wait_seconds", round2((System.nanoTime() - s0) / 1e9));
            sources.put(name, info);
        });
        all.removeIf(s -> s.service() == null || props.ignoreServices().contains(s.service()));
        all.sort(Comparator.comparingDouble(Signal::score).reversed().thenComparing(Signal::service).thenComparing(Signal::summary));
        return new Report(wStart, wEnd, bStart, wStart, List.copyOf(all), sources, round2((System.nanoTime() - t0) / 1e9), props);
    }

    record Win(Instant start, Instant end, Instant baseStart, Instant baseEnd) {
        double minutes() {
            return Duration.between(start, end).toSeconds() / 60.0;
        }

        double baseMinutes() {
            return Duration.between(baseStart, baseEnd).toSeconds() / 60.0;
        }
    }

    private ServiceRef ref(String service) {
        return new ServiceRef(telemetry.cluster(), telemetry.namespace(), service);
    }

    /** Подстановки шаблонов PromQL: $kinds — виды спанов, $rate — окно rate(). */
    private String kinds(String q) {
        return q.replace("$kinds", props.spanKinds()).replace("$rate", props.rateWindow() == null ? "2m" : props.rateWindow());
    }

    // ---------------------------------------------------------------- метрики

    List<Signal> metricSignals(Win w, SourceGate gate) {
        gate.require(SourceGate.METRICS);
        List<Signal> out = new ArrayList<>();
        int asked = 0, failed = 0;
        RuntimeException last = null;
        for (SignalProperties.MetricSpec spec : props.metrics()) {
            String q = kinds(spec.query());
            if (gate.disabled().contains(SourceGate.TRACES) && SourceGate.spanDerived(q)) {
                continue; // без трассировок метрик по спанам не существует
            }
            asked++;
            List<MetricSeries> series;
            try {
                series = metrics.queryRange(q, w.baseStart(), w.end(), props.step().toSeconds() + "s");
            } catch (RuntimeException e) {
                log.warn("metric {} failed: {}", spec.name(), e.getMessage());
                failed++;
                last = e;
                continue;
            }
            Robust.Direction dir = Robust.Direction.of(spec.direction());
            for (MetricSeries s : series) {
                String svc = s.labels().get(spec.serviceLabel());
                if (svc == null || svc.isBlank()) {
                    continue;
                }
                Split sp = split(s.points(), w.start());
                Robust.Shift sh = Robust.shift(sp.base, sp.win, props.minPts(), spec.relFloor(), spec.absFloor(), dir);
                if (sh.onset() < 0 || !passes(sh.z(), dir) || Math.abs(sh.z()) < props.theta()) {
                    continue;
                }
                double score = Robust.metricScore(sh.z(), props.theta());
                Instant onset = sp.winTimes.get(sh.onset());
                String summary = "%s %s -> %s since %s (z=%s)".formatted(spec.name(), fmt(sh.baseMedian(), spec.unit()),
                        fmt(sh.windowMedian(), spec.unit()), HM.format(onset), z(sh.z()));
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("metric", spec.name());
                d.put("median_b", sh.baseMedian());
                d.put("median_w_tail", sh.windowMedian());
                d.put("scale", sh.scale());
                d.put("z", sh.z());
                d.put("onset", onset.toString());
                out.add(new Signal(ref(svc), "metric", summary, round2(score), new Provenance("prometheus", q, svc), d));
            }
        }
        if (asked > 0 && failed == asked) {
            // Не ответил ни один запрос — источник недоступен. Иначе отказ Prometheus выглядел бы как «сигналов нет».
            throw last;
        }
        return out;
    }

    private static boolean passes(double z, Robust.Direction dir) {
        return switch (dir) {
            case UP -> z > 0;
            case DOWN -> z < 0;
            case BOTH -> true;
        };
    }

    /** Точки ряда: норма B (до начала W) и окно W, время точек окна. */
    record Split(double[] base, double[] win, List<Instant> winTimes) {
    }

    static Split split(List<MetricSeries.Point> pts, Instant wStart) {
        List<Double> b = new ArrayList<>(), wv = new ArrayList<>();
        List<Instant> wt = new ArrayList<>();
        for (MetricSeries.Point p : pts) {
            if (p.t().isBefore(wStart)) {
                b.add(p.v());
            } else {
                wv.add(p.v());
                wt.add(p.t());
            }
        }
        return new Split(b.stream().mapToDouble(Double::doubleValue).toArray(), wv.stream().mapToDouble(Double::doubleValue).toArray(), wt);
    }

    // ---------------------------------------------------------------- спаны

    /**
     * Спаны: операции сервиса (span metrics, посчитаны Collector'ом из всех спанов) — рост доли ошибок
     * err_W − err_B и рост p95 (решение 60). Для лучших — примеры trace ID из Tempo.
     */
    List<Signal> spanSignals(Win w) {
        String step = props.step().toSeconds() + "s";
        String sel = "span_kind=~\"$kinds\"";
        String qCalls = kinds("sum by (service_name, span_name) (rate(traces_span_metrics_calls_total{" + sel + "}[$rate]))");
        String qErr = kinds("sum by (service_name, span_name) (rate(traces_span_metrics_calls_total{" + sel
                + ", status_code=\"STATUS_CODE_ERROR\"}[$rate]))");
        String qP95 = kinds("histogram_quantile(0.95, sum by (service_name, span_name, le) "
                + "(rate(traces_span_metrics_duration_milliseconds_bucket{" + sel + "}[$rate])))");
        Map<String, Map<Instant, Double>> calls = byOp(metrics.queryRange(qCalls, w.baseStart(), w.end(), step));
        Map<String, Map<Instant, Double>> errs = byOp(metrics.queryRange(qErr, w.baseStart(), w.end(), step));
        Map<String, Map<Instant, Double>> p95 = byOp(metrics.queryRange(qP95, w.baseStart(), w.end(), step));
        double stepSec = props.step().toSeconds();

        record Cand(Signal signal, String svc, String op, boolean errors, double p95b, Instant onset) {
        }
        List<Cand> cands = new ArrayList<>();
        for (var e : calls.entrySet()) {
            String[] key = e.getKey().split("\\|", 2);
            String svc = key[0], op = key[1];
            TreeMap<Instant, Double> c = new TreeMap<>(e.getValue());
            Map<Instant, Double> er = errs.getOrDefault(e.getKey(), Map.of());
            // Ошибки: норма — доля за всё B, окно — самый «плохой» хвост W (решение 59).
            double cb = 0, ebs = 0;
            List<Instant> wt = new ArrayList<>();
            List<double[]> wv = new ArrayList<>();
            for (var p : c.entrySet()) {
                double cv = finite(p.getValue()), ev = finite(er.getOrDefault(p.getKey(), 0.0));
                if (p.getKey().isBefore(w.start())) {
                    cb += cv;
                    ebs += ev;
                } else {
                    wt.add(p.getKey());
                    wv.add(new double[] {cv, ev});
                }
            }
            double errB = cb > 0 ? ebs / cb : 0;
            double errW = 0, callsW = 0;
            int onsetIdx = -1;
            double cs = 0, es = 0;
            for (int i = wv.size() - 1; i >= 0; i--) {
                cs += wv.get(i)[0];
                es += wv.get(i)[1];
                int len = wv.size() - i;
                double n = cs * stepSec;
                if (len >= props.minPts() && n >= props.spanMinCalls() && cs > 0 && es / cs >= errW) {
                    errW = es / cs;
                    callsW = n;
                    onsetIdx = i;
                }
            }
            double errScore = Math.max(0, errW - errB);
            // Задержка: p95 хвоста против нормы, рост «во сколько раз» (с проверкой на шум через z).
            Map<Instant, Double> lat = p95.getOrDefault(e.getKey(), Map.of());
            List<MetricSeries.Point> latPts = new TreeMap<>(lat).entrySet().stream()
                    .map(x -> new MetricSeries.Point(x.getKey(), x.getValue())).toList();
            Split ls = split(latPts, w.start());
            Robust.Shift sh = Robust.shift(ls.base, ls.win, props.minPts(), 0.1, 1.0, Robust.Direction.UP);
            double latScore = 0;
            if (sh.onset() >= 0 && sh.z() >= props.theta() && sh.baseMedian() >= 0) {
                // Сглаживание как «+1» у логов: 2 → 22 мс — не рост «в 11 раз» (решение 60).
                double sm = props.latencySmoothingMs();
                latScore = Robust.growthScore((sh.windowMedian() + sm) / (sh.baseMedian() + sm), props.k());
            }
            double score = Math.max(errScore, latScore);
            if (score < props.minScore()) {
                continue;
            }
            boolean errors = errScore >= latScore;
            Instant onset = errors ? (onsetIdx >= 0 ? wt.get(onsetIdx) : w.start()) : ls.winTimes.get(sh.onset());
            List<String> parts = new ArrayList<>();
            if (errScore >= props.minScore()) {
                parts.add("errors %s -> %s of ~%d calls".formatted(pct(errB), pct(errW), Math.round(callsW)));
            }
            if (latScore >= props.minScore()) {
                parts.add("p95 %s -> %s".formatted(fmt(sh.baseMedian(), "ms"), fmt(sh.windowMedian(), "ms")));
            }
            String summary = "operation \"%s\": %s since %s".formatted(op, String.join(", ", parts), HM.format(onset));
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("operation", op);
            d.put("err_b", errB);
            d.put("err_w_tail", errW);
            d.put("calls_w_tail", callsW);
            d.put("p95_b", sh.baseMedian());
            d.put("p95_w_tail", sh.windowMedian());
            d.put("onset", onset.toString());
            cands.add(new Cand(new Signal(ref(svc), "span", summary, round2(score), new Provenance("prometheus", qCalls, svc + "|" + op), d),
                    svc, op, errors, sh.baseMedian(), onset));
        }
        cands.sort(Comparator.comparingDouble((Cand c) -> c.signal().score()).reversed());
        // Примеры trace ID для лучших сигналов — параллельно: поиск в Tempo самый медленный шаг.
        List<Future<Signal>> futures = new ArrayList<>();
        for (int i = 0; i < cands.size(); i++) {
            Cand c = cands.get(i);
            if (i >= props.traceExamples()) {
                futures.add(java.util.concurrent.CompletableFuture.completedFuture(c.signal()));
                continue;
            }
            futures.add(pool.submit(() -> withExample(c.signal(), c.svc(), c.op(), c.errors(), c.p95b(), c.onset(), w.end())));
        }
        List<Signal> out = new ArrayList<>();
        for (Future<Signal> f : futures) {
            try {
                out.add(f.get());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    private Signal withExample(Signal s, String svc, String op, boolean errors, double p95b, Instant from, Instant to) {
        String tq = errors
                ? "{ resource.service.name = \"%s\" && name = \"%s\" && status = error }".formatted(svc, esc(op))
                : "{ resource.service.name = \"%s\" && name = \"%s\" && duration > %dms }".formatted(svc, esc(op),
                        Math.max(1, Math.round(Double.isFinite(p95b) ? p95b : 1)));
        try {
            List<Map<String, Object>> found = traces.search(tq, from, to, 1);
            if (!found.isEmpty()) {
                String id = String.valueOf(found.getFirst().get("trace_id"));
                Map<String, Object> d = new LinkedHashMap<>(s.details());
                d.put("example_trace", id);
                return new Signal(s.s(), s.type(), s.summary() + ", e.g. trace " + id, s.score(), new Provenance("tempo", tq, id), d);
            }
        } catch (RuntimeException e) {
            log.debug("tempo example failed: {}", e.getMessage());
        }
        return s;
    }

    private static Map<String, Map<Instant, Double>> byOp(List<MetricSeries> series) {
        Map<String, Map<Instant, Double>> out = new HashMap<>();
        for (MetricSeries s : series) {
            String svc = s.labels().get("service_name"), op = s.labels().get("span_name");
            if (svc == null || op == null) {
                continue;
            }
            Map<Instant, Double> m = out.computeIfAbsent(svc + "|" + op, k -> new HashMap<>());
            s.points().forEach(p -> m.merge(p.t(), p.v(), Double::sum));
        }
        return out;
    }

    // ---------------------------------------------------------------- логи

    /**
     * Логи WARN и выше: шаблоны Drain по сервисам, частота в минуту в хвосте W против нормы B.
     * Строки берутся выборкой по кускам окна; частоты масштабируются по точному счёту Loki.
     */
    List<Signal> logSignals(Win w) {
        String sel = props.logSelector();
        Map<String, Double> trueW = countBy(sel, w.start(), w.end());
        Map<String, Double> trueB = countBy(sel, w.baseStart(), w.baseEnd());
        Map<String, Drain> drains = new TreeMap<>();
        Map<String, int[]> sampled = new HashMap<>(); // svc -> [W, B]
        sample(sel, w.baseStart(), w.baseEnd(), "B", drains, sampled);
        sample(sel, w.start(), w.end(), "W", drains, sampled);

        int bins = Math.max(1, (int) Math.ceil(w.minutes()));
        int minBins = Math.max(1, (int) Math.round(props.minPts() * props.step().toSeconds() / 60.0));
        List<Signal> out = new ArrayList<>();
        for (var e : drains.entrySet()) {
            String svc = e.getKey();
            int[] n = sampled.get(svc);
            double fW = n[0] == 0 ? 1 : Math.max(1, trueW.getOrDefault(svc, (double) n[0]) / n[0]);
            double fB = n[1] == 0 ? 1 : Math.max(1, trueB.getOrDefault(svc, (double) n[1]) / n[1]);
            for (Drain.Template t : e.getValue().templates()) {
                int cw = t.count("W"), cb = t.count("B");
                if (cw == 0) {
                    continue;
                }
                double[] perMin = new double[bins];
                for (long ms : t.times("W")) {
                    int i = (int) Math.min(bins - 1, Math.max(0, (ms - w.start().toEpochMilli()) / 60000));
                    perMin[i] += fW;
                }
                double[] tail = Robust.maxSuffixMean(perMin, minBins);
                double rW = tail[0], rB = cb * fB / w.baseMinutes();
                boolean isNew = cb == 0;
                double score;
                if (isNew) {
                    score = cw >= props.logMinCount() ? 1.0 : 0.5;
                } else {
                    score = Robust.growthScore((rW + 1) / (rB + 1), props.k());
                }
                if (score < props.minScore()) {
                    continue;
                }
                String text = t.text();
                // Первый токен шаблона — уровень (строка подаётся в Drain как «[level] message»).
                String level = text.contains(" ") ? text.substring(0, text.indexOf(' ')) : text;
                String body = text.substring(level.length()).strip();
                Instant onset = w.start().plusSeconds(60L * (long) tail[1]);
                String summary = "log %s x%d in W (%s/min since %s vs %s/min in B%s): \"%s\"".formatted(level,
                        Math.round(cw * fW), rate(rW), HM.format(onset), rate(rB), isNew ? ", NEW" : "", clip(body, 200));
                String q = "{service_name=\"%s\"} |= \"%s\"".formatted(svc, esc(t.anchor()));
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("template", text);
                d.put("example", clip(t.example(), 300));
                d.put("count_w", cw * fW);
                d.put("count_b", cb * fB);
                d.put("rate_w_tail", rW);
                d.put("rate_b", rB);
                d.put("new", isNew);
                out.add(new Signal(ref(svc), "log", summary, round2(score), new Provenance("loki", q, null), d));
            }
        }
        return out;
    }

    private Map<String, Double> countBy(String sel, Instant start, Instant end) {
        long sec = Math.max(60, Duration.between(start, end).toSeconds());
        Map<String, Double> out = new HashMap<>();
        for (MetricsProvider.Sample s : logs.metric("sum by (service_name) (count_over_time(%s[%ds]))".formatted(sel, sec), end)) {
            out.put(s.labels().getOrDefault("service_name", "?"), s.value());
        }
        return out;
    }

    private void sample(String sel, Instant start, Instant end, String tag, Map<String, Drain> drains, Map<String, int[]> sampled) {
        Instant c = start;
        while (c.isBefore(end)) {
            Instant ce = c.plus(props.logChunk()).isAfter(end) ? end : c.plus(props.logChunk());
            for (LogRecord l : logs.query(sel, c, ce, props.logSampleLimit())) {
                String svc = l.s().service();
                if (svc == null) {
                    continue;
                }
                String level = l.level() == null ? "warn" : l.level();
                drains.computeIfAbsent(svc, k -> new Drain(props.drainSimilarity()))
                        .add("[" + level + "] " + l.message(), tag, l.t().toEpochMilli());
                sampled.computeIfAbsent(svc, k -> new int[2])["W".equals(tag) ? 0 : 1]++;
            }
            c = ce;
        }
    }

    // ---------------------------------------------------------------- K8s

    /** События K8s за W (и завершения контейнеров): берём все, балл — по причине из конфига. */
    List<Signal> k8sSignals(Win w) {
        List<K8sEvent> events = new ArrayList<>(cluster.events(w.start(), w.end()));
        events.addAll(cluster.terminations(w.start(), w.end()));
        Map<String, List<K8sEvent>> groups = new TreeMap<>();
        for (K8sEvent e : events) {
            if (e.s().service() == null) {
                continue;
            }
            groups.computeIfAbsent(e.s().service() + "|" + e.reason(), k -> new ArrayList<>()).add(e);
        }
        List<Signal> out = new ArrayList<>();
        for (var g : groups.values()) {
            K8sEvent first = g.getFirst(), last = g.getLast();
            double score = props.k8sWeight(first.reason());
            if (score < props.minScore()) {
                continue;
            }
            String summary = "k8s %s %s x%d since %s: %s".formatted(first.type(), first.reason(), g.size(), HM.format(first.t()),
                    clip(last.message(), 160));
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("reason", first.reason());
            d.put("count", g.size());
            d.put("objects", g.stream().map(K8sEvent::object).distinct().limit(5).toList());
            out.add(new Signal(first.s(), "k8s", summary, round2(score), first.rho(), d));
        }
        return out;
    }

    // ---------------------------------------------------------------- формат

    static String fmt(double v, String unit) {
        if (!Double.isFinite(v)) {
            return "n/a";
        }
        return switch (unit == null ? "" : unit) {
            case "ratio" -> pct(v);
            case "ms" -> v >= 1000 ? String.format(Locale.ROOT, "%.2f s", v / 1000) : String.format(Locale.ROOT, "%.0f ms", v);
            case "bytes" -> String.format(Locale.ROOT, "%.0f MiB", v / 1048576);
            case "cores" -> String.format(Locale.ROOT, "%.3f cores", v);
            case "req/s" -> String.format(Locale.ROOT, "%.2f req/s", v);
            default -> String.format(Locale.ROOT, Math.abs(v) >= 100 ? "%.0f" : "%.3g", v)
                    + (unit == null || unit.isBlank() ? "" : " " + unit);
        };
    }

    static String pct(double v) {
        double p = v * 100;
        return String.format(Locale.ROOT, p > 0 && p < 1 ? "%.1f%%" : "%.0f%%", p);
    }

    private static String z(double z) {
        return Math.abs(z) >= 100 ? (z > 0 ? ">100" : "<-100") : String.format(Locale.ROOT, "%.1f", z);
    }

    private static String rate(double r) {
        return String.format(Locale.ROOT, r >= 10 ? "%.0f" : "%.1f", r);
    }

    static String clip(String s, int n) {
        if (s == null) {
            return "";
        }
        String x = s.replace('\n', ' ').strip();
        return x.length() > n ? x.substring(0, n) + "…" : x;
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static double finite(Double v) {
        return v == null || !Double.isFinite(v) ? 0 : v;
    }

    static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
