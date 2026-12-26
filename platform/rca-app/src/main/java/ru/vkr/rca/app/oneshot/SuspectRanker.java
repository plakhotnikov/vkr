package ru.vkr.rca.app.oneshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Отбор подозреваемых (docs/4.4, раздел 1). Странность сервиса a(v) = max score его сигналов.
 *
 * <p>С графом (S1, S4): кандидаты — от сервисов алертов V_A вниз на d_down и вверх на d_up;
 * «самый глубокий странный»: rank(v) = a(v)·(1 − γ·max_{u ∈ out(v)} a(u)) + δ·k8s(v).
 * Без графа (S3): кандидаты — V_A и сервисы с a(v) ≥ порога, порядок по a(v).
 */
public final class SuspectRanker {

    /**
     * @param dDown глубина вниз по рёбрам от V_A
     * @param dUp глубина вверх
     * @param gamma γ — насколько странность вызываемых снимает подозрение с вызывающего
     * @param delta δ — надбавка за событие K8s (деплой, OOMKilled, рестарт)
     * @param topK сколько подозреваемых отдавать
     * @param noGraphThreshold S3: порог a(v) для кандидата без графа
     * @param k8sStrong балл события K8s, с которого k8s(v) = 1
     */
    public record Params(int dDown, int dUp, double gamma, double delta, int topK, double noGraphThreshold, double k8sStrong) {
    }

    /**
     * @param depth глубина от ближайшего сервиса алерта (вниз +, вверх −; null — вне окрестности)
     * @param worstCallee вызываемый сервис с наибольшей странностью (null — нет)
     */
    public record Suspect(String service, double rank, double anomaly, boolean k8s, Integer depth, String worstCallee,
            double worstCalleeAnomaly, boolean alerted) {
    }

    /** Результат: подозреваемые по убыванию ранга и множество кандидатов (для рёбер в контексте). */
    public record Ranking(List<Suspect> suspects, Set<String> candidates, Set<String> alertServices, boolean usedGraph,
            String note) {
    }

    private SuspectRanker() {
    }

    public static Map<String, Double> anomaly(Collection<SignalItem> signals) {
        Map<String, Double> a = new HashMap<>();
        signals.forEach(s -> a.merge(s.service(), s.score(), Math::max));
        return a;
    }

    static Set<String> k8sFlagged(Collection<SignalItem> signals, double strong) {
        Set<String> out = new LinkedHashSet<>();
        signals.stream().filter(s -> "k8s".equals(s.type()) && s.score() >= strong).forEach(s -> out.add(s.service()));
        return out;
    }

    public static Ranking rank(Set<String> alertServices, List<SignalItem> signals, CallGraph graph, boolean useGraph, Params p) {
        Map<String, Double> a = anomaly(signals);
        Set<String> k8s = k8sFlagged(signals, p.k8sStrong());
        if (useGraph && !graph.isEmpty()) {
            return withGraph(alertServices, a, k8s, graph, p);
        }
        return withoutGraph(alertServices, a, k8s, signals, p, useGraph ? "graph is empty: ranked by anomaly" : null);
    }

    private static Ranking withGraph(Set<String> va, Map<String, Double> a, Set<String> k8s, CallGraph g, Params p) {
        List<String> anchors = va.stream().filter(g::contains).toList();
        String note = null;
        Map<String, Integer> depth;
        Set<String> cands = new LinkedHashSet<>(va);
        if (anchors.isEmpty()) {
            // Алерт не на вершине графа (например, лаг группы Kafka): кандидаты — все странные сервисы.
            note = "alert services not in the call graph: candidates = all anomalous services";
            depth = new HashMap<>();
            a.forEach((v, x) -> {
                if (x > 0) {
                    cands.add(v);
                }
            });
        } else {
            depth = g.neighbourhood(anchors, p.dDown(), p.dUp());
            cands.addAll(depth.keySet());
        }
        List<Suspect> out = new ArrayList<>();
        for (String v : cands) {
            double av = a.getOrDefault(v, 0.0);
            String worst = null;
            double worstA = 0;
            for (String u : g.callees(v)) {
                double au = a.getOrDefault(u, 0.0);
                if (au > worstA) {
                    worstA = au;
                    worst = u;
                }
            }
            boolean kv = k8s.contains(v);
            double r = av * (1 - p.gamma() * worstA) + p.delta() * (kv ? 1 : 0);
            out.add(new Suspect(v, round(r), av, kv, depth.get(v), worst, worstA, va.contains(v)));
        }
        out.sort(Comparator.comparingDouble(Suspect::rank).reversed()
                .thenComparing(Comparator.comparingDouble(Suspect::anomaly).reversed())
                .thenComparing(s -> s.depth() == null ? 0 : -s.depth())
                .thenComparing(Suspect::service));
        return new Ranking(out.subList(0, Math.min(p.topK(), out.size())), cands, va, true, note);
    }

    private static Ranking withoutGraph(Set<String> va, Map<String, Double> a, Set<String> k8s, List<SignalItem> signals, Params p,
            String note) {
        Set<String> cands = new LinkedHashSet<>(va);
        a.forEach((v, x) -> {
            if (x >= p.noGraphThreshold()) {
                cands.add(v);
            }
        });
        Map<String, Long> strong = new HashMap<>();
        signals.stream().filter(s -> s.score() >= p.noGraphThreshold()).forEach(s -> strong.merge(s.service(), 1L, Long::sum));
        List<Suspect> out = new ArrayList<>();
        for (String v : cands) {
            double av = a.getOrDefault(v, 0.0);
            out.add(new Suspect(v, round(av), av, k8s.contains(v), null, null, 0, va.contains(v)));
        }
        out.sort(Comparator.comparingDouble(Suspect::anomaly).reversed()
                .thenComparing(s -> s.k8s() ? 0 : 1)
                .thenComparing(s -> -strong.getOrDefault(s.service(), 0L))
                .thenComparing(Suspect::service));
        return new Ranking(out.subList(0, Math.min(p.topK(), out.size())), cands, va, false, note);
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
