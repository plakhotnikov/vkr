package ru.vkr.rca.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.app.eval.Evaluator;
import ru.vkr.rca.app.oneshot.CallGraph;
import ru.vkr.rca.app.oneshot.ContextPacker;
import ru.vkr.rca.app.oneshot.SignalItem;
import ru.vkr.rca.app.oneshot.SuspectRanker;

class OneShotLogicTest {

    static final SuspectRanker.Params P = new SuspectRanker.Params(3, 1, 0.8, 0.3, 5, 0.5, 0.8);

    static SignalItem sig(String svc, String type, double score, String summary) {
        return new SignalItem(svc, type, score, summary, "test", Map.of());
    }

    static CallGraph.RawEdge e(String c, String s, double req, double failed) {
        return new CallGraph.RawEdge(c, s, "", req, failed, false);
    }

    /** Пример из 4.4: frontend → checkout → payment, ошибки у всех трёх; у payment вызываемые в порядке. */
    @Test
    void deepestAnomalousServiceWins() {
        CallGraph g = CallGraph.of(List.of(e("frontend", "checkout", 100, 0), e("checkout", "payment", 50, 0)),
                List.of(e("frontend", "checkout", 100, 30), e("checkout", "payment", 50, 25)), Map.of(), List.of());
        List<SignalItem> s = List.of(sig("frontend", "metric", 0.9, "errors"), sig("checkout", "metric", 1.0, "errors"),
                sig("payment", "span", 0.95, "Charge errors"));
        var r = SuspectRanker.rank(Set.of("frontend"), s, g, true, P);
        assertThat(r.suspects().getFirst().service()).isEqualTo("payment");
        assertThat(r.suspects().stream().map(SuspectRanker.Suspect::service)).containsExactly("payment", "checkout", "frontend");
        // Без графа (S3) первым идёт просто самый странный — checkout.
        var noGraph = SuspectRanker.rank(Set.of("frontend"), s, g, false, P);
        assertThat(noGraph.suspects().getFirst().service()).isEqualTo("checkout");
        assertThat(noGraph.usedGraph()).isFalse();
    }

    @Test
    void k8sEventAddsDelta() {
        CallGraph g = CallGraph.of(List.of(e("checkout", "email", 10, 0), e("checkout", "payment", 10, 0)),
                List.of(e("checkout", "email", 10, 5)), Map.of(), List.of());
        List<SignalItem> s = List.of(sig("checkout", "log", 0.5, "failed to send"), sig("email", "k8s", 1.0, "OOMKilled"),
                sig("email", "metric", 0.6, "memory"), sig("payment", "metric", 0.7, "cpu"));
        var r = SuspectRanker.rank(Set.of("checkout"), s, g, true, P);
        assertThat(r.suspects().getFirst().service()).isEqualTo("email");
        assertThat(r.suspects().getFirst().k8s()).isTrue();
        assertThat(r.suspects().getFirst().rank()).isEqualTo(1.3);
    }

    @Test
    void alertOffGraphFallsBackToAllAnomalous() {
        CallGraph g = CallGraph.of(List.of(e("checkout", "fraud-detection", 10, 0)), List.of(), Map.of(), List.of());
        var r = SuspectRanker.rank(Set.of("kafka-group-x"), List.of(sig("fraud-detection", "metric", 0.9, "lag")), g, true, P);
        assertThat(r.note()).contains("not in the call graph");
        assertThat(r.suspects().stream().map(SuspectRanker.Suspect::service)).contains("fraud-detection");
    }

    @Test
    void graphAppliesAliasesAndDropsServiceNodes() {
        CallGraph g = CallGraph.of(List.of(e("product-catalog", "postgresql", 10, 0), e("user", "frontend-proxy", 5, 0)), List.of(),
                Map.of("postgresql", "astronomy-db"), List.of("user"));
        assertThat(g.callees("product-catalog")).containsExactly("astronomy-db");
        assertThat(g.contains("user")).isFalse();
    }

    /** Граф из YAML: статистики нет, но ранжирование работает на тех же рёбрах. */
    @Test
    void declaredEdgesWorkWithoutStatistics() {
        List<CallGraph.RawEdge> yaml = List.of(new CallGraph.RawEdge("frontend", "checkout", "", 0, 0, true),
                new CallGraph.RawEdge("checkout", "payment", "", 0, 0, true));
        CallGraph g = CallGraph.of(yaml, yaml, Map.of(), List.of());
        var r = SuspectRanker.rank(Set.of("frontend"), List.of(sig("frontend", "log", 0.9, "e"), sig("checkout", "log", 1.0, "e"),
                sig("payment", "log", 0.95, "e")), g, true, P);
        assertThat(r.usedGraph()).isTrue();
        assertThat(r.suspects().getFirst().service()).isEqualTo("payment");
        assertThat(g.edges()).allMatch(CallGraph.EdgeStat::declared);
    }

    @Test
    void packerGuaranteesSuspectsThenUsesValuePerToken() {
        List<SignalItem> s = List.of(
                sig("a", "log", 0.9, "x".repeat(400)), // тяжёлый
                sig("b", "metric", 0.8, "short"),
                sig("b", "metric", 0.8, "short two"),
                sig("c", "metric", 0.8, "short three"),
                sig("d", "metric", 0.2, "weak"));
        // Вес = длина строки в символах / 4 — грубо как токены.
        var packed = ContextPacker.pack(s, List.of("a", "d"), 140, t -> t.length() / 4);
        List<String> services = packed.lines().stream().map(l -> l.signal().service()).toList();
        assertThat(services.subList(0, 2)).containsExactly("a", "d"); // гарантия подозреваемым, в порядке ранга
        assertThat(packed.lines().getFirst().id()).isEqualTo("S1");
        assertThat(packed.lines().getFirst().guaranteed()).isTrue();
        assertThat(packed.tokens()).isLessThanOrEqualTo(140);
        assertThat(packed.refTexts().get("S1")).startsWith("[S1] a log 0.90:");
        assertThat(services).contains("b", "c");
    }

    @Test
    void packerReportsSuspectWithoutRoom() {
        var packed = ContextPacker.pack(List.of(sig("a", "log", 0.9, "x".repeat(400))), List.of("a", "z"), 10, t -> t.length() / 4);
        assertThat(packed.lines()).isEmpty();
        assertThat(packed.suspectsWithoutSignal()).containsExactly("a", "z");
    }

    @Test
    void evaluatorCountsHitsAndCause() {
        Map<String, Object> card = Map.of("id", "payment-failure-50", "ground_truth", Map.of("service", "payment", "cause_group", "code_error"));
        Map<String, Object> answer = Map.of("hypotheses", List.of(
                Map.of("service", "checkout", "cause_group", "dependency_failure"),
                Map.of("service", "PaymentService", "cause_group", "code_error")));
        Map<String, Object> ev = Evaluator.evaluate(card, answer);
        assertThat(ev).containsEntry("hit_at_1", false).containsEntry("hit_at_3", true).containsEntry("truth_rank", 2)
                .containsEntry("cause_at_1", false);
        Map<String, Object> multi = Map.of("ground_truth", Map.of("services", List.of("kafka", "fraud-detection"), "cause_group", "messaging"));
        assertThat(Evaluator.evaluate(multi, Map.of("hypotheses", List.of(Map.of("service", "fraud-detection")))))
                .containsEntry("hit_at_1", true).containsEntry("cause_at_1", null);
    }
}
