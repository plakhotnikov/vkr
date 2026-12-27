package ru.vkr.rca.app.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ru.vkr.rca.app.application.error.NotFoundException;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunFilter;
import ru.vkr.rca.app.domain.run.RunSummary;
import ru.vkr.rca.app.storage.IncidentRepository;
import ru.vkr.rca.app.storage.RunSummaryReader;

/** Инциденты: ручная регистрация и чтение. Инциденты по webhook создаёт {@link AlertNotificationService}. */
@Service
public class IncidentService {

    private static final String MANUAL_ALERT = "ManualInvestigation";
    private static final String MANUAL_SEVERITY = "manual";

    /** Инцидент со всем, что к нему относится. */
    public record Details(Incident incident, List<Alert> lateAlerts, List<RunSummary> runs) {
    }

    private final IncidentRepository incidents;
    private final RunSummaryReader runs;
    private final IdGenerator ids;
    private final RcaProperties props;
    private final Clock clock;

    IncidentService(IncidentRepository incidents, RunSummaryReader runs, IdGenerator ids, RcaProperties props, Clock clock) {
        this.incidents = incidents;
        this.runs = runs;
        this.ids = ids;
        this.props = props;
        this.clock = clock;
    }

    @Transactional
    public Incident registerManual(List<Alert> alerts) {
        Incident incident = Incident.fromAlerts(ids.manualIncident(), alerts, Instant.now(clock), props.before(), props.base());
        incidents.insert(incident, null);
        return incident;
    }

    /** Алерт для ручного запуска по сервису. */
    static Alert manualAlert(String service, Instant at) {
        return new Alert(MANUAL_ALERT, Map.of("service_name", service), MANUAL_SEVERITY, at, Alert.FIRING, Map.of());
    }

    @Transactional(readOnly = true)
    public Incident get(String id) {
        return incidents.find(id).orElseThrow(() -> notFound(id));
    }

    @Transactional(readOnly = true)
    public Details details(String id) {
        return new Details(get(id), incidents.lateAlerts(id), runs.find(RunFilter.ofIncident(id)));
    }

    /** @param since null — все */
    @Transactional(readOnly = true)
    public List<Incident> findSince(Instant since) {
        return incidents.findSince(since == null ? Instant.EPOCH : since);
    }

    @Transactional(readOnly = true)
    public long countOpen() {
        return incidents.countOpen();
    }

    private static NotFoundException notFound(String id) {
        return new NotFoundException("инцидента", id);
    }
}
