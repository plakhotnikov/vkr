package ru.vkr.rca.app.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import ru.vkr.rca.app.ApplicationTest;
import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.answer.Recommendation;
import ru.vkr.rca.app.domain.answer.RecommendationKind;
import ru.vkr.rca.app.domain.answer.ReferenceCheck;
import ru.vkr.rca.app.domain.answer.ReferenceChecker;
import ru.vkr.rca.app.domain.evaluation.Evaluator;
import ru.vkr.rca.app.domain.evaluation.ScenarioCard;
import ru.vkr.rca.app.domain.evaluation.StepHit;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.review.Review;
import ru.vkr.rca.app.domain.run.RecordedConditions;
import ru.vkr.rca.app.domain.run.RunFilter;
import ru.vkr.rca.app.domain.run.RunLimits;
import ru.vkr.rca.app.domain.run.RunRecord;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.RunSummary;
import ru.vkr.rca.app.domain.run.RunTiming;
import ru.vkr.rca.app.domain.run.StepCall;
import ru.vkr.rca.app.domain.run.StopReason;
import ru.vkr.rca.app.domain.run.TokenUsage;
import ru.vkr.rca.app.domain.run.ToolCall;

class StorageTest extends ApplicationTest {

    @Autowired
    IncidentRepository incidents;
    @Autowired
    RunRepository runs;
    @Autowired
    RunSummaryReader summaries;
    @Autowired
    ReviewRepository reviews;

    private static RunRecord run(Incident incident) {
        Hypothesis step = Hypothesis.ofStep("checkout", "dependency_failure", "s", List.of("S1"));
        Answer answer = new Answer(List.of(
                new Hypothesis(null, "payment", "code_error", "s", "e", List.of("R1", "S1", "R7"),
                        List.of(new Recommendation(RecommendationKind.CHECK, "a", List.of("R1")), new Recommendation(RecommendationKind.FIX, "b", List.of()))),
                new Hypothesis(null, "cart", "other", "s", "e", List.of("S1"), List.of())), List.of("traces"));
        ScenarioCard card = new ScenarioCard("payment-failure-50", "train", null,
                new ScenarioCard.GroundTruth("payment", null, "code_error", null, null), null, null);
        // NUL в логах: PostgreSQL его не хранит — запуск не должен из-за этого потеряться.
        ToolCall call = new ToolCall("R1", 1, "query_logs", Map.of("logql", "a\u0000b", "path", "c:\\u0000"), true, 0.2, 5, "pay\u0000ment");
        return new RunRecord("run-1", incident, card.id(), "S5", "test", new RecordedConditions(List.of("logs", "traces"), "static"), "m", "v",
                new RunLimits(12, 120000, TestData.BEFORE, 1, 3, 4000), TestData.T0,
                List.of(new RunStep(1, 100, 20, 90L, null, null, "logs", List.of(new StepCall("R1", "query_logs", true)), List.of(step))),
                List.of(call), new TokenUsage(100, 10, 20, 1), new RunTiming(1, 0.2, 1.5), StopReason.FINAL_ANSWER,
                new StoredContext(Map.of("prompt", "p")), answer, ReferenceChecker.check(answer, Map.of("R1", "payment", "S1", "cart")),
                Evaluator.evaluate(card, answer, new TreeMap<>(Map.of(1, List.of(step)))), null);
    }

    private Incident savedIncident() {
        Incident incident = TestData.incident("i1");
        incidents.insert(incident, null);
        return incident;
    }

    @Test
    void protocolSurvivesRoundTrip() {
        RunRecord saved = run(savedIncident());
        runs.insert(saved);
        RunRecord read = runs.find("run-1").orElseThrow();
        // Отличия от исходного: NUL вырезан, у гипотез появились id, построчные отметки ссылок лежат в evidence.
        assertThat(read).usingRecursiveComparison().ignoringFields("calls", "referenceChecks", "answer.hypotheses.id", "steps.hypotheses.id",
                "steps.hypotheses.recommendations").isEqualTo(saved);
        assertThat(read.calls()).containsExactly(new ToolCall("R1", 1, "query_logs", Map.of("logql", "ab", "path", "c:\\u0000"), true, 0.2, 5, "payment"));
        assertThat(read.referenceChecks()).containsExactly(new ReferenceCheck(1, 4, 3, 2, List.of("R7"), null), new ReferenceCheck(2, 1, 1, 1, List.of(), null));
        assertThat(read.evaluation().byStep()).containsExactly(new StepHit(1, false, false));
        assertThat(read.answer().hypotheses()).allSatisfy(h -> assertThat(h.id()).isNotNull());
        assertThat(runs.find("no")).isEmpty();
    }

    @Test
    void summaryFiltersAndReviewsReplace() {
        runs.insert(run(savedIncident()));
        assertThat(summaries.find(new RunFilter(null, null, null, "other"))).isEmpty();
        RunSummary row = summaries.find(new RunFilter("i1", "payment-failure-50", "S5", "test")).getFirst();
        assertThat(row).extracting(RunSummary::hitAt1, RunSummary::services, RunSummary::refs, RunSummary::refsExist, RunSummary::seconds)
                .containsExactly(true, List.of("payment", "cart"), 5, 4, 1.5);

        long answer = db.sql("select id from hypothesis where step is null and rank = 1").query(Long.class).single();
        long step = db.sql("select id from hypothesis where step = 1").query(Long.class).single();
        assertThat(reviews.save(answer, new Review("v", true, null, 1, null))).isTrue();
        Review replaced = new Review("v", true, true, 2, "ok");
        assertThat(reviews.save(answer, replaced)).isTrue();
        assertThat(reviews.save(step, replaced)).isFalse();
        assertThat(reviews.findByRun("run-1")).singleElement().satisfies(r -> assertThat(r.review()).isEqualTo(replaced));
    }

    /** Поздние алерты отбираются по признаку late, а не по порядку. */
    @Test
    void lateAlertsAreSelectedByFlag() {
        savedIncident();
        incidents.addLateAlerts("i1", List.of(TestData.alert("Late", "ad", TestData.T0)));
        db.sql("update alert set position = -position").update();
        assertThat(incidents.lateAlerts("i1")).extracting("name").containsExactly("Late");
        assertThat(incidents.find("i1").orElseThrow().alerts()).extracting("name").containsExactly("HighErrorRate");
        assertThat(incidents.allAlerts("i1")).hasSize(2);
    }

    /** Раньше на каждый инцидент списка уходил отдельный запрос за алертами. */
    @Test
    void listLoadsAlertsWithOneQuery() {
        for (int i = 0; i < 5; i++) {
            incidents.insert(TestData.incident("i" + i), null);
        }
        Logger logger = (Logger) LoggerFactory.getLogger(JdbcTemplate.class);
        ListAppender<ILoggingEvent> queries = new ListAppender<>();
        queries.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(queries);
        try {
            List<Incident> found = incidents.findSince(Instant.EPOCH);
            assertThat(found).hasSize(5).allSatisfy(i -> assertThat(i.alerts()).hasSize(1));
        } finally {
            logger.detachAppender(queries);
            logger.setLevel(null);
        }
        assertThat(new ArrayList<>(queries.list)).filteredOn(e -> e.getFormattedMessage().contains("Executing prepared SQL statement")).hasSize(2);
    }
}
