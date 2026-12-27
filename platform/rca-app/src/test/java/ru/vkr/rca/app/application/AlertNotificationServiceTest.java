package ru.vkr.rca.app.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import ru.vkr.rca.app.ApplicationTest;
import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.application.NotificationResult.Outcome;
import ru.vkr.rca.app.application.error.RejectedRequestException;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;

import static ru.vkr.rca.app.TestData.alert;

/** Приём уведомлений Alertmanager: один инцидент на группу, повторы, гонки, атомарность. */
class AlertNotificationServiceTest extends ApplicationTest {

    private static final String GROUP = "{}:{namespace=\"otel-demo\"}";

    /** Недавно: последнее уведомление сравнивается с настоящими часами. */
    private final Instant start = Instant.now().minusSeconds(600);

    @Autowired
    AlertNotificationService notifications;
    @Autowired
    IncidentService incidents;

    private NotificationResult notify(String group, boolean resolved, Alert... alerts) {
        return notifications.handle(new GroupNotification(group, resolved, List.of(alerts), Map.of("groupKey", group)));
    }

    /** Kafka из спринта 3: рестарт accounting и лаг fraud-detection — один инцидент. */
    @Test
    void lateAlertOfTheGroupJoinsTheSameIncident() {
        Alert restart = alert("ContainerRestarts", "accounting", start);
        Alert lag = alert("KafkaConsumerLag", "fraud-detection", start.plusSeconds(180));
        String id = notify(GROUP, false, restart).incidentId();
        Incident created = incidents.get(id);
        assertThat(notify(GROUP, false, restart, lag)).isEqualTo(new NotificationResult(Outcome.DUPLICATE, id, 1));
        assertThat(notify(GROUP, false, restart, lag)).isEqualTo(new NotificationResult(Outcome.DUPLICATE, id, 0));
        // Вход диагностики не меняется: окна и алерты — как при создании.
        assertThat(incidents.get(id)).isEqualTo(created);
        assertThat(created.alerts()).hasSize(1);
        assertThat(incidents.details(id).lateAlerts()).extracting(Alert::name).containsExactly("KafkaConsumerLag");
        assertThat(notify(GROUP, true)).isEqualTo(new NotificationResult(Outcome.RESOLVED, id, 0));
        assertThat(incidents.countOpen()).isZero();
        assertThat(count("webhook_event")).isEqualTo(4);
    }

    /** Платформа не работала, когда группа погасла: новая поломка не должна попасть в старый инцидент. */
    @Test
    void lostResolveDoesNotSwallowNextIncident() {
        String first = notify(GROUP, false, alert("A", "cart", start)).incidentId();
        NotificationResult next = notify(GROUP, false, alert("B", "ad", Instant.now().plusSeconds(5)));
        assertThat(next.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(next.incidentId()).isNotEqualTo(first);
        assertThat(incidents.countOpen()).isEqualTo(1);
    }

    @Test
    void groupsDoNotMix() {
        String first = notify("g1", false, alert("A", "cart", start)).incidentId();
        assertThat(notify("g2", false, alert("A", "cart", start)).incidentId()).isNotEqualTo(first);
        assertThat(incidents.countOpen()).isEqualTo(2);
    }

    /** Alertmanager доставляет «хотя бы один раз»: уведомление может прийти повторно уже после «resolved». */
    @Test
    void redeliveryAfterResolveDoesNotCreateAnIncident() {
        Alert alert = alert("A", "cart", start);
        String id = notify(GROUP, false, alert).incidentId();
        notify(GROUP, true);
        assertThat(notify(GROUP, false, alert)).isEqualTo(new NotificationResult(Outcome.DUPLICATE, id, 0));
        assertThat(notify(GROUP, false, alert("A", "cart", start.plusSeconds(60))).outcome()).isEqualTo(Outcome.CREATED);
    }

    @Test
    void repeatedAlertInsideOneNotificationIsStoredOnce() {
        Alert alert = alert("A", "cart", start);
        assertThat(incidents.get(notify(GROUP, false, alert, alert).incidentId()).alerts()).hasSize(1);
        Alert late = alert("B", "ad", start);
        assertThat(notify(GROUP, false, alert, late, late).lateAlerts()).isEqualTo(1);
    }

    @Test
    void notificationWithoutFiringAlertsIsIgnored() {
        Alert firing = alert("A", "cart", start);
        Alert resolved = new Alert("A", firing.labels(), "critical", start, "resolved", Map.of());
        assertThat(notify(GROUP, false, resolved)).isEqualTo(new NotificationResult(Outcome.IGNORED, null, 0));
        assertThat(count("incident")).isZero();
    }

    @Test
    void concurrentDeliveriesCreateOneIncidentAndLoseNoLateAlert() throws Exception {
        Alert first = alert("A", "cart", start);
        List<NotificationResult> created = inParallel(8, i -> notify(GROUP, false, first));
        assertThat(created).extracting(NotificationResult::outcome).containsOnlyOnce(Outcome.CREATED);
        assertThat(created).extracting(NotificationResult::incidentId).containsOnly(created.getFirst().incidentId());
        List<NotificationResult> late = inParallel(8, i -> notify(GROUP, false, first, alert("Late" + i / 2, "ad", start)));
        assertThat(late.stream().mapToInt(NotificationResult::lateAlerts).sum()).isEqualTo(4);
        assertThat(incidents.details(created.getFirst().incidentId()).lateAlerts()).extracting(Alert::name)
                .containsExactlyInAnyOrder("Late0", "Late1", "Late2", "Late3");
        assertThat(count("webhook_event")).isEqualTo(16);
    }

    /** Журнал webhook не записался — нет и инцидента: Alertmanager повторит доставку, и ничего не потеряется. */
    @Test
    void incidentAndWebhookLogAreWrittenTogether() {
        db.sql("alter table webhook_event add constraint broken check (false) not valid").update();
        try {
            assertThatThrownBy(() -> notify(GROUP, false, alert("A", "cart", start))).isNotNull();
            assertThat(count("incident")).isZero();
        } finally {
            db.sql("alter table webhook_event drop constraint broken").update();
        }
        assertThat(notify(GROUP, false, alert("A", "cart", start)).outcome()).isEqualTo(Outcome.CREATED);
    }

    @Test
    void alertFromTheFutureIsRejected() {
        assertThatThrownBy(() -> notify(GROUP, false, alert("A", "cart", Instant.now().plus(TestData.BASE)))).isInstanceOf(RejectedRequestException.class);
        assertThat(count("webhook_event")).isZero();
    }

    /** До рефакторинга ID был из одного времени, и одновременные запросы получали одинаковый. */
    @Test
    void simultaneousManualIncidentsGetDifferentIds() throws Exception {
        List<Incident> registered = inParallel(16, i -> incidents.registerManual(List.of(alert("A", "cart", start))));
        assertThat(registered).extracting(Incident::id).doesNotHaveDuplicates();
        assertThat(count("incident")).isEqualTo(16);
    }

    private interface Task<T> {
        T run(int index);
    }

    private static <T> List<T> inParallel(int threads, Task<T> task) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<T>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                tasks.add(() -> task.run(index));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> result : pool.invokeAll(tasks)) {
                results.add(result.get());
            }
            return results;
        }
    }
}
