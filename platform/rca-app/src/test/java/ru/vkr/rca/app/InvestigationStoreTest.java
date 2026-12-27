package ru.vkr.rca.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.RefChecker;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.eval.Evaluator;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.run.RunConditions;
import ru.vkr.rca.app.store.InvestigationStore;

/** Хранилище на настоящем PostgreSQL. Без Docker пропускается. */
@Testcontainers(disabledWithoutDocker = true)
class InvestigationStoreTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:18");
    static InvestigationStore store;
    static JdbcClient db;

    private static final Instant T0 = TestData.T0;
    private static final String G = "{}:{namespace=\"otel-demo\"}";

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        db = JdbcClient.create(ds);
        store = new InvestigationStore(db, new TransactionTemplate(new JdbcTransactionManager(ds)));
    }

    @BeforeEach
    void clean() {
        db.sql("truncate incident cascade").update();
    }

    private static InvestigationStore.GroupUpdate notify(String id, boolean resolved, Instant at, Alert... alerts) {
        return store.groupNotification(G, resolved, List.of(alerts), at,
                f -> Incident.fromAlerts(id, f, at, Duration.ofMinutes(15), Duration.ofHours(1)));
    }

    /** Kafka из спринта 3: рестарт accounting и лаг fraud-detection — один инцидент. */
    @Test
    void lateAlertOfTheGroupJoinsTheSameIncident() {
        Alert a = TestData.alert("ContainerRestarts", "accounting", T0), b = TestData.alert("KafkaConsumerLag", "fraud-detection", T0.plusSeconds(180));
        assertThat(notify("i1", false, T0.plusSeconds(120), a).status()).isEqualTo("created");
        assertThat(notify("i2", false, T0.plusSeconds(240), a, b)).isEqualTo(new InvestigationStore.GroupUpdate("duplicate", "i1", 1));
        assertThat(notify("i3", false, T0.plusSeconds(360), a, b).lateAlerts()).isZero();
        // Вход диагностики не меняется: окна и алерты — как при создании.
        Incident inc = store.incident("i1").orElseThrow();
        assertThat(inc.alerts()).containsExactly(a);
        assertThat(inc.window().end()).isEqualTo(T0.plusSeconds(120));
        assertThat(store.lateAlerts("i1")).containsExactly(b);
        assertThat(notify("-", true, T0.plusSeconds(600)).status()).isEqualTo("resolved");
        assertThat(store.openIncidents()).isZero();
        assertThat(notify("i4", false, T0.plusSeconds(4000), TestData.alert("X", "ad", T0.plusSeconds(3900))).status()).isEqualTo("created");
    }

    /** Платформа не работала, когда группа погасла: новая поломка не должна попасть в старый инцидент. */
    @Test
    void lostResolveDoesNotSwallowNextIncident() {
        notify("i1", false, T0.plusSeconds(120), TestData.alert("A", "cart", T0));
        assertThat(notify("i2", false, T0.plusSeconds(7200), TestData.alert("B", "ad", T0.plusSeconds(7000)))).extracting("status", "incidentId")
                .containsExactly("created", "i2");
        assertThat(store.openIncidents()).isEqualTo(1);
    }

    private static RunProtocol protocol(Incident inc) {
        RunProtocol p = new RunProtocol();
        p.runId = "run-1";
        p.incident = inc;
        p.strategy = "S5";
        p.series = "test";
        p.model = "m";
        p.promptVersion = "v";
        p.limits = TestData.props("").limits();
        p.conditions = new RunConditions(List.of("traces", "logs"), "static");
        p.startedAt = "2026-12-26T12:05:00Z";
        p.stopReason = "final_answer";
        p.context = Map.of("prompt", "p");
        p.addUsage(100, 10, 20);
        p.addTime("total_seconds", 1.5);
        p.steps.add(Map.of("step", 1, "input_tokens", 100L, "output_tokens", 20L, "next_check", "logs", "hypotheses",
                List.of(Map.of("service", "checkout", "cause_group", "dependency_failure", "subtype", "s", "evidence", List.of("S1")))));
        // NUL в логах: PostgreSQL его не хранит — запуск не должен из-за этого потеряться.
        p.calls.add(Map.of("id", "R1", "step", 1, "tool", "query_logs", "args", Map.of("logql", "a\u0000b", "path", "c:\\u0000"), "ok", true,
                "seconds", 0.2, "chars", 5, "result", "pay\u0000ment"));
        p.answer = Map.of("hypotheses", List.of(
                Map.of("service", "payment", "cause_group", "code_error", "subtype", "s", "explanation", "e", "evidence", List.of("R1", "S1", "R7"),
                        "recommendations", List.of(Map.of("kind", "check", "action", "a", "evidence", List.of("R1")),
                                Map.of("kind", "fix", "action", "b", "evidence", List.of()))),
                Map.of("service", "cart", "cause_group", "other", "subtype", "s", "explanation", "e", "evidence", List.of("S1"), "recommendations", List.of())),
                "missing", List.of("traces"));
        p.refCheck = RefChecker.check(p.answer, Map.of("R1", "payment", "S1", "cart"));
        p.scenario = "payment-failure-50";
        p.evaluation = Evaluator.evaluate(Map.of("id", p.scenario, "split", "train", "ground_truth", Map.of("service", "payment", "cause_group", "code_error")), p);
        return p;
    }

    @Test
    void protocolSurvivesRoundTrip() {
        Incident inc = TestData.incident("i1");
        store.saveIncident(inc);
        RunProtocol p = protocol(inc);
        store.saveRun(p);
        JsonMapper json = JsonMapper.builder().build();
        String saved = json.writeValueAsString(store.run("run-1").orElseThrow()).replaceAll("\"id\":\\d+,", "");
        // Отличия от исходного — только NUL и построчные отметки ссылок (они лежат в evidence).
        String expected = json.writeValueAsString(p).replace("a\\u0000b", "ab").replace("pay\\u0000ment", "payment")
                .replaceAll(",?\"items\":\\[[^]]*]", "");
        JsonNode a = json.readTree(saved), b = json.readTree(expected);
        for (String f : List.of("incident", "strategy", "series", "limits", "conditions", "steps", "calls", "usage", "timing", "answer", "context", "scenario")) {
            assertThat(a.get(f)).as(f).isEqualTo(b.get(f));
        }
        assertThat(a.get("refCheck").toString()).contains("\"refs\":4", "\"exist\":3", "\"on_topic\":2", "[\"R7\"]");
        assertThat(a.get("evaluation").get("hit_at_1").asBoolean()).isTrue();
        assertThat(a.get("evaluation").get("by_step").get(0).get("hit_at_1").asBoolean()).isFalse();
    }

    @Test
    void summaryFiltersAndReviewsReplace() {
        Incident inc = TestData.incident("i1");
        store.saveIncident(inc);
        store.saveRun(protocol(inc));
        assertThat(store.runs(null, null, null, "other")).isEmpty();
        Map<String, Object> row = store.runs("i1", "payment-failure-50", "S5", "test").getFirst();
        assertThat(row).containsEntry("hit_at_1", true).containsEntry("services", List.of("payment", "cart")).containsEntry("refs", 5)
                .containsEntry("refs_exist", 4).containsEntry("seconds", 1.5);

        long fin = db.sql("select id from hypothesis where step is null and rank = 1").query(Long.class).single();
        long mid = db.sql("select id from hypothesis where step = 1").query(Long.class).single();
        assertThat(store.saveReview(fin, new InvestigationStore.Review("v", true, null, 1, null))).isTrue();
        assertThat(store.saveReview(fin, new InvestigationStore.Review("v", true, true, 2, "ok"))).isTrue();
        assertThat(store.saveReview(mid, new InvestigationStore.Review("v", true, true, 2, null))).isFalse();
        assertThat(store.reviews("run-1")).singleElement().satisfies(r -> assertThat(r).containsEntry("recommendation_score", 2)
                .containsEntry("evidence_supports", true));
    }
}
