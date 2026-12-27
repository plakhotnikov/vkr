package ru.vkr.rca.app.application;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ru.vkr.rca.app.application.NotificationResult.Outcome;
import ru.vkr.rca.app.application.error.ErrorCode;
import ru.vkr.rca.app.application.error.RejectedRequestException;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.storage.IncidentRepository;
import ru.vkr.rca.app.storage.IncidentRepository.OpenIncident;

/**
 * Группа алертов → инцидент (решение 7). Группа — весь namespace (решение 71), поэтому одна поломка с
 * несколькими алертами даёт один инцидент; две одновременные поломки тоже склеятся в один — это
 * ограничение. Окна W и B фиксируются в момент приёма.
 */
@Service
public class AlertNotificationService {

    private static final Logger log = LoggerFactory.getLogger(AlertNotificationService.class);

    private final IncidentRepository incidents;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final RcaProperties props;
    private final Clock clock;

    AlertNotificationService(IncidentRepository incidents, ApplicationEventPublisher events, IdGenerator ids, RcaProperties props, Clock clock) {
        this.incidents = incidents;
        this.events = events;
        this.ids = ids;
        this.props = props;
        this.clock = clock;
    }

    /** Состояние группы и запись в журнал webhook меняются вместе; уведомления одной группы выполняются по очереди. */
    @Transactional
    public NotificationResult handle(GroupNotification notification) {
        Instant receivedAt = Instant.now(clock);
        incidents.lockGroup(notification.groupKey());
        NotificationResult result = update(notification, receivedAt);
        incidents.logWebhook(receivedAt, notification.groupKey(), result.outcome().code(), result.incidentId(), notification.payload());
        log.info("webhook: {}, инцидент {}, алерты {}, поздних {}", result.outcome().code(), result.incidentId(),
                notification.alerts().stream().map(a -> a.name() + ":" + a.service().orElse("?")).toList(), result.lateAlerts());
        if (result.outcome() == Outcome.CREATED) {
            events.publishEvent(new IncidentCreated(result.incidentId()));
        }
        return result;
    }

    private NotificationResult update(GroupNotification notification, Instant receivedAt) {
        Optional<OpenIncident> open = incidents.findOpen(notification.groupKey());
        String openId = open.map(OpenIncident::id).orElse(null);
        if (notification.resolved()) {
            open.ifPresent(o -> incidents.resolve(o.id(), receivedAt));
            return new NotificationResult(Outcome.RESOLVED, openId, 0);
        }
        List<Alert> firing = distinct(notification.alerts().stream().filter(Alert::firing).toList());
        if (firing.isEmpty()) {
            return new NotificationResult(Outcome.IGNORED, openId, 0);
        }
        if (open.isPresent()) {
            // Если ни один алерт не начался до прошлого уведомления, «resolved» прошлого инцидента потерян
            // (платформа не работала): закрываем его и заводим новый.
            Instant lastSeenAt = open.get().lastSeenAt();
            if (notification.alerts().stream().anyMatch(a -> !a.startsAt().isAfter(lastSeenAt))) {
                return new NotificationResult(Outcome.DUPLICATE, openId, addLate(openId, firing, receivedAt));
            }
            incidents.resolve(openId, receivedAt);
        } else {
            Optional<String> redelivered = resolvedIncidentOf(notification.groupKey(), firing);
            if (redelivered.isPresent()) {
                return new NotificationResult(Outcome.DUPLICATE, redelivered.get(), 0);
            }
        }
        Incident incident = newIncident(firing, receivedAt);
        incidents.insert(incident, notification.groupKey());
        return new NotificationResult(Outcome.CREATED, incident.id(), 0);
    }

    /** Окна W и B и вход диагностики зафиксированы при создании: новые алерты только дописываются. */
    private int addLate(String incidentId, List<Alert> firing, Instant receivedAt) {
        List<Alert> known = incidents.allAlerts(incidentId);
        List<Alert> late = firing.stream().filter(a -> known.stream().noneMatch(a::sameOccurrence)).toList();
        incidents.addLateAlerts(incidentId, late);
        incidents.seen(incidentId, receivedAt);
        return late.size();
    }

    /** Уведомление доставлено повторно уже после «resolved»: те же срабатывания новый инцидент не создают. */
    private Optional<String> resolvedIncidentOf(String groupKey, List<Alert> firing) {
        return incidents.findLastResolved(groupKey).filter(id -> {
            List<Alert> known = incidents.allAlerts(id);
            return firing.stream().allMatch(a -> known.stream().anyMatch(a::sameOccurrence));
        });
    }

    private Incident newIncident(List<Alert> firing, Instant receivedAt) {
        try {
            return Incident.fromAlerts(ids.alertIncident(), firing, receivedAt, props.before(), props.base());
        } catch (IllegalArgumentException e) {
            throw new RejectedRequestException(ErrorCode.VALIDATION_FAILED, "alerts.startsAt", e.getMessage());
        }
    }

    private static List<Alert> distinct(List<Alert> alerts) {
        List<Alert> unique = new ArrayList<>();
        alerts.stream().filter(a -> unique.stream().noneMatch(a::sameOccurrence)).forEach(unique::add);
        return unique;
    }
}
