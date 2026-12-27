package ru.vkr.rca.app.domain.ranking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.app.domain.graph.CallGraph;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Ranking;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect;

class SuspectRankerTest {

    private static final SuspectRanker.Params PARAMS = new SuspectRanker.Params(3, 1, 0.8, 0.3, 5, 0.5, 0.8);

    private static Signal signal(String service, String type, double score) {
        return new Signal(service, type, score, "s");
    }

    private static CallGraph.RawEdge edge(String client, String server, double requests, double failed) {
        return new CallGraph.RawEdge(client, server, "", requests, failed, false);
    }

    private static CallGraph graph(List<CallGraph.RawEdge> baseline, List<CallGraph.RawEdge> window) {
        return CallGraph.of(baseline, window, Map.of(), List.of());
    }

    private static List<String> services(Ranking ranking) {
        return ranking.suspects().stream().map(Suspect::service).toList();
    }

    /** Пример из 4.4: frontend → checkout → payment, ошибки у всех трёх; у payment вызываемые в порядке. */
    @Test
    void deepestAnomalousServiceWins() {
        CallGraph graph = graph(List.of(edge("frontend", "checkout", 100, 0), edge("checkout", "payment", 50, 0)),
                List.of(edge("frontend", "checkout", 100, 30), edge("checkout", "payment", 50, 25)));
        List<Signal> signals = List.of(signal("frontend", "metric", 0.9), signal("checkout", "metric", 1.0), signal("payment", "span", 0.95));
        assertThat(services(SuspectRanker.rank(Set.of("frontend"), signals, graph, true, PARAMS))).containsExactly("payment", "checkout", "frontend");
        // Без графа (S3) первым идёт просто самый странный — checkout.
        Ranking withoutGraph = SuspectRanker.rank(Set.of("frontend"), signals, graph, false, PARAMS);
        assertThat(services(withoutGraph)).startsWith("checkout");
        assertThat(withoutGraph.usedGraph()).isFalse();
    }

    @Test
    void k8sEventAddsDelta() {
        CallGraph graph = graph(List.of(edge("checkout", "email", 10, 0), edge("checkout", "payment", 10, 0)), List.of(edge("checkout", "email", 10, 5)));
        List<Signal> signals = List.of(signal("checkout", "log", 0.5), signal("email", "k8s", 1.0), signal("email", "metric", 0.6),
                signal("payment", "metric", 0.7));
        Suspect first = SuspectRanker.rank(Set.of("checkout"), signals, graph, true, PARAMS).suspects().getFirst();
        assertThat(first).extracting(Suspect::service, Suspect::k8s, Suspect::rank).containsExactly("email", true, 1.3);
    }

    @Test
    void alertOffGraphFallsBackToAllAnomalous() {
        CallGraph graph = graph(List.of(edge("checkout", "fraud-detection", 10, 0)), List.of());
        Ranking ranking = SuspectRanker.rank(Set.of("kafka-group-x"), List.of(signal("fraud-detection", "metric", 0.9)), graph, true, PARAMS);
        assertThat(ranking.note()).contains("not in the call graph");
        assertThat(services(ranking)).contains("fraud-detection");
    }

    @Test
    void graphAppliesAliasesAndDropsServiceNodes() {
        CallGraph graph = CallGraph.of(List.of(edge("product-catalog", "postgresql", 10, 0), edge("user", "frontend-proxy", 5, 0)), List.of(),
                Map.of("postgresql", "astronomy-db"), List.of("user"));
        assertThat(graph.callees("product-catalog")).containsExactly("astronomy-db");
        assertThat(graph.contains("user")).isFalse();
    }

    /** Граф из YAML: статистики нет, но ранжирование работает на тех же рёбрах. */
    @Test
    void declaredEdgesWorkWithoutStatistics() {
        List<CallGraph.RawEdge> declared = List.of(new CallGraph.RawEdge("frontend", "checkout", "", 0, 0, true),
                new CallGraph.RawEdge("checkout", "payment", "", 0, 0, true));
        CallGraph graph = graph(declared, declared);
        Ranking ranking = SuspectRanker.rank(Set.of("frontend"), List.of(signal("frontend", "log", 0.9), signal("checkout", "log", 1.0),
                signal("payment", "log", 0.95)), graph, true, PARAMS);
        assertThat(ranking.usedGraph()).isTrue();
        assertThat(services(ranking)).startsWith("payment");
        assertThat(graph.edges()).allMatch(CallGraph.EdgeStat::declared);
    }

    @Test
    void withoutSignalsOnlyAlertServicesRemain() {
        Ranking noGraph = SuspectRanker.rank(Set.of("checkout"), List.of(), CallGraph.EMPTY, true, PARAMS);
        assertThat(services(noGraph)).containsExactly("checkout");
        assertThat(noGraph.note()).contains("graph is empty");
        assertThat(SuspectRanker.rank(Set.of(), List.of(), CallGraph.EMPTY, false, PARAMS).suspects()).isEmpty();
    }

    /** При равных баллах порядок не зависит от порядка сигналов: иначе повторы запуска давали бы разный ответ. */
    @Test
    void equalScoresAreOrderedByName() {
        List<Signal> signals = List.of(signal("quote", "metric", 0.9), signal("ad", "metric", 0.9), signal("cart", "metric", 0.9));
        CallGraph graph = graph(List.of(edge("frontend", "quote", 1, 0), edge("frontend", "ad", 1, 0), edge("frontend", "cart", 1, 0)), List.of());
        for (boolean useGraph : new boolean[] {true, false}) {
            assertThat(services(SuspectRanker.rank(Set.of(), signals, graph, useGraph, PARAMS))).containsExactly("ad", "cart", "quote");
            assertThat(services(SuspectRanker.rank(Set.of(), signals.reversed(), graph, useGraph, PARAMS))).containsExactly("ad", "cart", "quote");
        }
    }
}
