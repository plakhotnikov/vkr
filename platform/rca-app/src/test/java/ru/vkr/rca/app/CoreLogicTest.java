package ru.vkr.rca.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.app.agent.AgentTestAccess;
import ru.vkr.rca.app.agent.RefChecker;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.TokenEstimator;

class CoreLogicTest {

    static final Instant T0 = Instant.parse("2026-11-20T12:00:00Z");

    @Test
    void incidentWindowsAreFixedFromEarliestAlert() {
        List<Alert> alerts = List.of(
                new Alert("A", Map.of(), "critical", T0.plus(Duration.ofMinutes(3)), "firing", Map.of()),
                new Alert("B", Map.of(), "warning", T0, "firing", Map.of()));
        Incident inc = Incident.fromAlerts("i1", alerts, T0.plus(Duration.ofMinutes(10)), Duration.ofMinutes(15), Duration.ofHours(1));
        assertThat(inc.t0()).isEqualTo(T0);
        assertThat(inc.window()).isEqualTo(new Incident.Window(T0.minus(Duration.ofMinutes(15)), T0.plus(Duration.ofMinutes(10))));
        assertThat(inc.baseline()).isEqualTo(new Incident.Window(T0.minus(Duration.ofMinutes(75)), T0.minus(Duration.ofMinutes(15))));
    }

    @Test
    void alertmanagerWebhookAndApiFormatsParse() {
        Alert hook = Alert.fromAlertmanager(Map.of("status", "firing",
                "labels", Map.of("alertname", "X", "severity", "critical"), "startsAt", "2026-11-20T12:00:00Z"));
        Alert api = Alert.fromAlertmanager(Map.of("status", Map.of("state", "active"),
                "labels", Map.of("alertname", "X"), "startsAt", "2026-11-20T12:00:00.123Z"));
        assertThat(hook.name()).isEqualTo("X");
        assertThat(hook.severity()).isEqualTo("critical");
        assertThat(api.status()).isEqualTo("firing");
    }

    @Test
    void refCheckMarksExistenceAndTopicWithoutDroppingHypotheses() {
        Map<String, Object> answer = Map.of("hypotheses", List.of(
                Map.of("service", "cart", "evidence", List.of("R1", "R2", "R9"),
                        "recommendations", List.of(Map.of("evidence", List.of("R1"))))));
        var marks = RefChecker.check(answer, Map.of("R1", "{\"svc\":\"cart\"}", "R2", "{\"svc\":\"valkey-cart\"}"));
        assertThat(marks).hasSize(1);
        assertThat(marks.getFirst()).containsEntry("refs", 4).containsEntry("exist", 3).containsEntry("on_topic", 2);
        assertThat(marks.getFirst().get("unknown").toString()).isEqualTo("[R9]");
    }

    /** Модель иногда пишет ссылку так, как видит её в тексте: «[R1]» (прогон kafka 26.12). */
    @Test
    void refsInBracketsAreTheSameRefs() {
        Map<String, Object> answer = Map.of("hypotheses", List.of(
                Map.of("service", "cart", "evidence", List.of("[R1]", " R1 ", "[R9]"))));
        var marks = RefChecker.check(answer, Map.of("R1", "cart"));
        assertThat(marks.getFirst()).containsEntry("refs", 3).containsEntry("exist", 2).containsEntry("on_topic", 2);
    }

    @Test
    void stallNeedsSameTopAndNoNewEvidence() {
        List<Boolean> none = List.of(false, false, false);
        assertThat(AgentTestAccess.stalled(Arrays.asList("a/x", "a/x", "a/x"), none, 3)).isTrue();
        assertThat(AgentTestAccess.stalled(Arrays.asList("a/x", "a/x", "a/x"), List.of(false, true, false), 3)).isFalse();
        assertThat(AgentTestAccess.stalled(Arrays.asList("b/x", "a/x", "a/x"), none, 3)).isFalse();
        assertThat(AgentTestAccess.stalled(Arrays.asList(null, null, null), none, 3)).isFalse();
        assertThat(AgentTestAccess.stalled(Arrays.asList("a/x", "a/x"), List.of(false, false), 3)).isFalse();
    }

    @Test
    void emptyToolResultsAreRecognised() {
        assertThat(AgentTestAccess.looksEmpty("{\"query\":\"q\",\"lines\":[]}")).isTrue();
        assertThat(AgentTestAccess.looksEmpty("{\"lines\":[{\"msg\":\"x\"}]}")).isFalse();
    }

    @Test
    void tokenizerCountsTokens() {
        assertThat(TokenEstimator.count("hello world")).isEqualTo(2);
    }
}
