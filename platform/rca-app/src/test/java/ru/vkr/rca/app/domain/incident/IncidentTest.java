package ru.vkr.rca.app.domain.incident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.app.TestData;

import static ru.vkr.rca.app.TestData.BASE;
import static ru.vkr.rca.app.TestData.BEFORE;
import static ru.vkr.rca.app.TestData.T0;

class IncidentTest {

    @Test
    void windowsAreFixedFromEarliestAlert() {
        List<Alert> alerts = List.of(TestData.alert("A", "a", T0.plus(Duration.ofMinutes(3))), TestData.alert("B", "b", T0));
        Incident incident = Incident.fromAlerts("i1", alerts, T0.plus(Duration.ofMinutes(10)), BEFORE, BASE);
        assertThat(incident.t0()).isEqualTo(T0);
        assertThat(incident.window()).isEqualTo(new Incident.Window(T0.minus(BEFORE), T0.plus(Duration.ofMinutes(10))));
        assertThat(incident.baseline()).isEqualTo(new Incident.Window(T0.minus(BEFORE).minus(BASE), T0.minus(BEFORE)));
        assertThat(incident.alertServices()).containsExactly("a", "b");
    }

    @Test
    void emptyWindowIsRejected() {
        List<Alert> future = List.of(TestData.alert("A", "a", T0.plus(BEFORE)));
        assertThatThrownBy(() -> Incident.fromAlerts("i1", future, T0, BEFORE, BASE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Incident.fromAlerts("i1", List.of(), T0, BEFORE, BASE)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sameOccurrenceIgnoresEverythingButLabelsAndStart() {
        Alert alert = TestData.alert("A", "cart", T0);
        Alert redelivered = new Alert("A", alert.labels(), "critical", T0, "resolved", Map.of("summary", "другой текст"));
        assertThat(alert.sameOccurrence(redelivered)).isTrue();
        assertThat(alert.sameOccurrence(TestData.alert("A", "cart", T0.plusSeconds(1)))).isFalse();
        assertThat(alert.sameOccurrence(TestData.alert("A", "ad", T0))).isFalse();
    }

    @Test
    void alertWithoutServiceLabelsHasNoService() {
        assertThat(new Alert("A", Map.of("service_name", " "), null, T0, Alert.FIRING, null).service()).isEmpty();
        assertThat(new Alert("A", Map.of("group", "fraud-detection"), null, T0, Alert.FIRING, null).service()).contains("fraud-detection");
    }
}
