package ru.vkr.rca.app.domain.ranking;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import ru.vkr.rca.app.domain.graph.CallGraph;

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

    public static Ranking rank(Set<String> alertServices, List<Signal> signals, CallGraph graph, boolean useGraph, Params params) {
        Map<String, Double> anomaly = anomaly(signals);
        Set<String> withK8sEvent = withK8sEvent(signals, params.k8sStrong());
        if (useGraph && !graph.isEmpty()) {
            return withGraph(alertServices, anomaly, withK8sEvent, graph, params);
        }
        return withoutGraph(alertServices, anomaly, withK8sEvent, signals, params, useGraph ? "graph is empty: ranked by anomaly" : null);
    }

    /** a(v): сервис → наибольший балл его сигналов. */
    private static Map<String, Double> anomaly(Collection<Signal> signals) {
        Map<String, Double> anomaly = new HashMap<>();
        signals.forEach(s -> anomaly.merge(s.service(), s.score(), Math::max));
        return anomaly;
    }

    private static Set<String> withK8sEvent(Collection<Signal> signals, double strong) {
        return signals.stream().filter(s -> Signal.K8S.equals(s.type()) && s.score() >= strong).map(Signal::service).collect(Collectors.toSet());
    }

    private static Ranking withGraph(Set<String> alertServices, Map<String, Double> anomaly, Set<String> withK8sEvent, CallGraph graph,
            Params params) {
        List<String> anchors = alertServices.stream().filter(graph::contains).toList();
        String note = null;
        Map<String, Integer> depth;
        Set<String> candidates = new LinkedHashSet<>(alertServices);
        if (anchors.isEmpty()) {
            // Алерт не на вершине графа (например, лаг группы Kafka): кандидаты — все странные сервисы.
            note = "alert services not in the call graph: candidates = all anomalous services";
            depth = Map.of();
            anomaly.forEach((service, score) -> {
                if (score > 0) {
                    candidates.add(service);
                }
            });
        } else {
            depth = graph.neighbourhood(anchors, params.dDown(), params.dUp());
            candidates.addAll(depth.keySet());
        }
        List<Suspect> suspects = new ArrayList<>();
        for (String service : candidates) {
            double own = anomaly.getOrDefault(service, 0.0);
            String worstCallee = null;
            double worst = 0;
            for (String callee : graph.callees(service)) {
                double calleeAnomaly = anomaly.getOrDefault(callee, 0.0);
                if (calleeAnomaly > worst) {
                    worst = calleeAnomaly;
                    worstCallee = callee;
                }
            }
            boolean k8s = withK8sEvent.contains(service);
            double rank = own * (1 - params.gamma() * worst) + params.delta() * (k8s ? 1 : 0);
            suspects.add(new Suspect(service, round(rank), own, k8s, depth.get(service), worstCallee, worst, alertServices.contains(service)));
        }
        suspects.sort(Comparator.comparingDouble(Suspect::rank).reversed()
                .thenComparing(Comparator.comparingDouble(Suspect::anomaly).reversed())
                .thenComparing(s -> s.depth() == null ? 0 : -s.depth())
                .thenComparing(Suspect::service));
        return new Ranking(top(suspects, params), candidates, alertServices, true, note);
    }

    private static Ranking withoutGraph(Set<String> alertServices, Map<String, Double> anomaly, Set<String> withK8sEvent, List<Signal> signals,
            Params params, String note) {
        Set<String> candidates = new LinkedHashSet<>(alertServices);
        anomaly.forEach((service, score) -> {
            if (score >= params.noGraphThreshold()) {
                candidates.add(service);
            }
        });
        Map<String, Long> strongSignals = new HashMap<>();
        signals.stream().filter(s -> s.score() >= params.noGraphThreshold()).forEach(s -> strongSignals.merge(s.service(), 1L, Long::sum));
        List<Suspect> suspects = new ArrayList<>();
        for (String service : candidates) {
            double own = anomaly.getOrDefault(service, 0.0);
            suspects.add(new Suspect(service, round(own), own, withK8sEvent.contains(service), null, null, 0, alertServices.contains(service)));
        }
        suspects.sort(Comparator.comparingDouble(Suspect::anomaly).reversed()
                .thenComparing(s -> s.k8s() ? 0 : 1)
                .thenComparing(s -> -strongSignals.getOrDefault(s.service(), 0L))
                .thenComparing(Suspect::service));
        return new Ranking(top(suspects, params), candidates, alertServices, false, note);
    }

    private static List<Suspect> top(List<Suspect> suspects, Params params) {
        return suspects.subList(0, Math.min(params.topK(), suspects.size()));
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }
}
