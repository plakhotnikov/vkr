package ru.vkr.rca.app.storage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;

import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;

/** Инциденты, их алерты и журнал webhook. Границы транзакций задают сервисы. */
@Repository
public class IncidentRepository {

    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {
    };

    /** Открытый инцидент группы Alertmanager. @param lastSeenAt последнее уведомление по группе */
    public record OpenIncident(String id, Instant lastSeenAt) {
    }

    /** Строка incident без алертов: алерты подгружаются пачкой. */
    private record IncidentRow(String id, Instant t0, Instant tRun, Incident.Window window, Incident.Window baseline) {

        Incident withAlerts(List<Alert> alerts) {
            return new Incident(id, alerts, t0, tRun, window, baseline);
        }
    }

    private record AlertRow(String incidentId, Alert alert) {
    }

    private final JdbcClient db;
    private final Columns columns;

    IncidentRepository(JdbcClient db, Columns columns) {
        this.db = db;
        this.columns = columns;
    }

    /** @param groupKey группа Alertmanager; null — ручной запуск */
    public void insert(Incident incident, String groupKey) {
        db.sql("""
                insert into incident (id, source, group_key, t0, t_run, window_start, window_end, baseline_start, baseline_end, last_seen_at)
                values (:id, :source, :group, :t0, :run, :ws, :we, :bs, :be, :run)""")
                .param("id", incident.id()).param("source", groupKey == null ? "manual" : "alertmanager").param("group", groupKey)
                .param("t0", Columns.time(incident.t0())).param("run", Columns.time(incident.tRun()))
                .param("ws", Columns.time(incident.window().start())).param("we", Columns.time(incident.window().end()))
                .param("bs", Columns.time(incident.baseline().start())).param("be", Columns.time(incident.baseline().end())).update();
        insertAlerts(incident.id(), incident.alerts(), 1, false);
    }

    private void insertAlerts(String incidentId, List<Alert> alerts, int firstPosition, boolean late) {
        int position = firstPosition;
        for (Alert alert : alerts) {
            db.sql("""
                    insert into alert (incident_id, position, name, severity, status, starts_at, labels, annotations, late)
                    values (:incident, :position, :name, :severity, :status, :starts, cast(:labels as jsonb), cast(:annotations as jsonb), :late)""")
                    .param("incident", incidentId).param("position", position++).param("name", Columns.text(alert.name()))
                    .param("severity", Columns.text(alert.severity())).param("status", alert.status())
                    .param("starts", Columns.time(alert.startsAt())).param("labels", columns.toJson(alert.labels()))
                    .param("annotations", columns.toJson(alert.annotations())).param("late", late).update();
        }
    }

    /** До конца транзакции другие уведомления той же группы ждут. */
    public void lockGroup(String groupKey) {
        db.sql("select pg_advisory_xact_lock(hashtext(:group))").param("group", groupKey).query((row, n) -> 1).single();
    }

    public Optional<OpenIncident> findOpen(String groupKey) {
        return db.sql("select id, last_seen_at from incident where group_key = :group and resolved_at is null").param("group", groupKey)
                .query((row, n) -> new OpenIncident(row.getString("id"), Columns.time(row, "last_seen_at"))).optional();
    }

    /** Последний закрытый инцидент группы. */
    public Optional<String> findLastResolved(String groupKey) {
        return db.sql("select id from incident where group_key = :group and resolved_at is not null order by t_run desc, id desc limit 1")
                .param("group", groupKey).query(String.class).optional();
    }

    public void resolve(String id, Instant at) {
        db.sql("update incident set resolved_at = :at where id = :id").param("at", Columns.time(at)).param("id", id).update();
    }

    public void seen(String id, Instant at) {
        db.sql("update incident set last_seen_at = :at where id = :id").param("at", Columns.time(at)).param("id", id).update();
    }

    /** Все алерты инцидента, в том числе поздние. */
    public List<Alert> allAlerts(String id) {
        return db.sql("select * from alert where incident_id = :id order by position").param("id", id).query((row, n) -> alert(row)).list();
    }

    /** Алерты группы, пришедшие после создания инцидента: в диагностику не входят. */
    public List<Alert> lateAlerts(String id) {
        return db.sql("select * from alert where incident_id = :id and late order by position").param("id", id)
                .query((row, n) -> alert(row)).list();
    }

    public void addLateAlerts(String id, List<Alert> alerts) {
        int last = db.sql("select coalesce(max(position), 0) from alert where incident_id = :id").param("id", id).query(Integer.class).single();
        insertAlerts(id, alerts, last + 1, true);
    }

    public Optional<Incident> find(String id) {
        return withAlerts(db.sql("select * from incident where id = :id").param("id", id).query((row, n) -> incident(row)).list())
                .stream().findFirst();
    }

    public List<Incident> findSince(Instant from) {
        return withAlerts(db.sql("select * from incident where t_run >= :from order by t_run").param("from", Columns.time(from))
                .query((row, n) -> incident(row)).list());
    }

    public long countOpen() {
        return db.sql("select count(*) from incident where resolved_at is null and group_key is not null").query(Long.class).single();
    }

    /** @param payload уведомление целиком — для разбора инцидентов приёма */
    public void logWebhook(Instant receivedAt, String groupKey, String outcome, String incidentId, Object payload) {
        db.sql("""
                insert into webhook_event (received_at, group_key, status, incident_id, payload)
                values (:received, :group, :status, :incident, cast(:payload as jsonb))""")
                .param("received", Columns.time(receivedAt)).param("group", groupKey).param("status", outcome).param("incident", incidentId)
                .param("payload", columns.toJson(payload)).update();
    }

    /** Алерты всех инцидентов — одним запросом. */
    private List<Incident> withAlerts(List<IncidentRow> incidents) {
        if (incidents.isEmpty()) {
            return List.of();
        }
        Map<String, List<Alert>> alerts = new LinkedHashMap<>();
        db.sql("select * from alert where incident_id = any(:ids) and not late order by incident_id, position")
                .param("ids", incidents.stream().map(IncidentRow::id).toArray(String[]::new))
                .query((row, n) -> new AlertRow(row.getString("incident_id"), alert(row))).list()
                .forEach(a -> alerts.computeIfAbsent(a.incidentId(), id -> new ArrayList<>()).add(a.alert()));
        return incidents.stream().map(i -> i.withAlerts(alerts.getOrDefault(i.id(), List.of()))).toList();
    }

    private static IncidentRow incident(ResultSet row) throws SQLException {
        return new IncidentRow(row.getString("id"), Columns.time(row, "t0"), Columns.time(row, "t_run"),
                new Incident.Window(Columns.time(row, "window_start"), Columns.time(row, "window_end")),
                new Incident.Window(Columns.time(row, "baseline_start"), Columns.time(row, "baseline_end")));
    }

    private Alert alert(ResultSet row) throws SQLException {
        return new Alert(row.getString("name"), columns.fromJson(row.getString("labels"), STRINGS), row.getString("severity"),
                Columns.time(row, "starts_at"), row.getString("status"), columns.fromJson(row.getString("annotations"), STRINGS));
    }
}
