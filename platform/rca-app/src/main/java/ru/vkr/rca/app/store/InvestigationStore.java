package ru.vkr.rca.app.store;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.run.RunConditions;

/**
 * Хранилище расследований в PostgreSQL: инциденты с алертами, протоколы запусков, гипотезы со ссылками
 * и рекомендациями, автооценка и оценка инженера. Схема — {@code db/migration}, ER-диаграмма — docs/4.3-storage.md.
 */
@Component
public class InvestigationStore {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {
    };

    /** Экранированный \\u0000 в JSON; чётные обратные косые перед ним — обычный текст. */
    private static final Pattern NUL = Pattern.compile("(?<!\\\\)((?:\\\\\\\\)*)\\\\u0000");

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    public InvestigationStore(JdbcClient db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    // ---------------------------------------------------------------- инциденты

    /** Ручной запуск: инцидент без группы Alertmanager. */
    public void saveIncident(Incident inc) {
        tx.executeWithoutResult(s -> insertIncident(inc, null));
    }

    private void insertIncident(Incident inc, String groupKey) {
        db.sql("""
                insert into incident (id, source, group_key, t0, t_run, window_start, window_end, baseline_start, baseline_end, last_seen_at)
                values (:id, :source, :group, :t0, :run, :ws, :we, :bs, :be, :run)""")
                .param("id", inc.id()).param("source", groupKey == null ? "manual" : "alertmanager").param("group", groupKey)
                .param("t0", ts(inc.t0())).param("run", ts(inc.tRun()))
                .param("ws", ts(inc.window().start())).param("we", ts(inc.window().end()))
                .param("bs", ts(inc.baseline().start())).param("be", ts(inc.baseline().end())).update();
        insertAlerts(inc.id(), inc.alerts(), 1, false);
    }

    private void insertAlerts(String incidentId, List<Alert> alerts, int from, boolean late) {
        int pos = from;
        for (Alert a : alerts) {
            db.sql("""
                    insert into alert (incident_id, position, name, severity, status, starts_at, labels, annotations, late)
                    values (:inc, :pos, :name, :sev, :status, :starts, cast(:labels as jsonb), cast(:ann as jsonb), :late)""")
                    .param("inc", incidentId).param("pos", pos++).param("name", a.name()).param("sev", a.severity())
                    .param("status", a.status()).param("starts", ts(a.startsAt())).param("labels", js(a.labels()))
                    .param("ann", js(a.annotations() == null ? Map.of() : a.annotations())).param("late", late).update();
        }
    }

    /** Что сделало уведомление группы: created | duplicate | resolved | ignored. */
    public record GroupUpdate(String status, String incidentId, int lateAlerts) {
    }

    /**
     * Уведомление Alertmanager по группе. Пока группа горит, это один инцидент; алерты, пришедшие позже,
     * дописываются с пометкой {@code late} — окна W и B и вход диагностики зафиксированы при создании.
     *
     * <p>Если ни один алерт уведомления не начался до прошлого уведомления, «resolved» прошлого инцидента
     * потерян (платформа не работала): закрываем его и заводим новый.
     *
     * @param all все алерты уведомления, включая погасшие
     * @param create новый инцидент по горящим алертам
     */
    public GroupUpdate groupNotification(String groupKey, boolean resolved, List<Alert> all, Instant received,
            java.util.function.Function<List<Alert>, Incident> create) {
        return tx.execute(s -> {
            // Повторные доставки одной группы не гонятся друг с другом.
            db.sql("select pg_advisory_xact_lock(hashtext(:g))").param("g", groupKey).query((rs, n) -> 1).single();
            record Open(String id, Instant lastSeen) {
            }
            Optional<Open> open = db.sql("select id, last_seen_at from incident where group_key = :g and resolved_at is null")
                    .param("g", groupKey).query((rs, n) -> new Open(rs.getString(1), instant(rs, 2))).optional();
            if (resolved) {
                open.ifPresent(o -> close(o.id(), received));
                return new GroupUpdate("resolved", open.map(Open::id).orElse(null), 0);
            }
            List<Alert> firing = all.stream().filter(a -> "firing".equals(a.status())).toList();
            if (firing.isEmpty()) {
                return new GroupUpdate("ignored", open.map(Open::id).orElse(null), 0);
            }
            if (open.isPresent()) {
                Open o = open.get();
                if (all.stream().anyMatch(a -> !a.startsAt().isAfter(o.lastSeen()))) {
                    int late = addLate(o.id(), firing);
                    db.sql("update incident set last_seen_at = :t where id = :id").param("t", ts(received)).param("id", o.id()).update();
                    return new GroupUpdate("duplicate", o.id(), late);
                }
                close(o.id(), received);
            }
            Incident inc = create.apply(firing);
            insertIncident(inc, groupKey);
            return new GroupUpdate("created", inc.id(), 0);
        });
    }

    private void close(String id, Instant at) {
        db.sql("update incident set resolved_at = :t where id = :id").param("t", ts(at)).param("id", id).update();
    }

    private int addLate(String id, List<Alert> firing) {
        List<Alert> known = alerts(id, true);
        List<Alert> fresh = firing.stream()
                .filter(a -> known.stream().noneMatch(k -> k.labels().equals(a.labels()) && k.startsAt().equals(a.startsAt()))).toList();
        insertAlerts(id, fresh, known.size() + 1, true);
        return fresh.size();
    }

    private List<Alert> alerts(String incidentId, boolean withLate) {
        return db.sql("select * from alert where incident_id = :id and (:late or not late) order by position")
                .param("id", incidentId).param("late", withLate)
                .query((rs, n) -> new Alert(rs.getString("name"), strings(rs.getString("labels")), rs.getString("severity"),
                        instant(rs, "starts_at"), rs.getString("status"), strings(rs.getString("annotations"))))
                .list();
    }

    private Incident incident(ResultSet rs) throws SQLException {
        return new Incident(rs.getString("id"), alerts(rs.getString("id"), false), instant(rs, "t0"), instant(rs, "t_run"),
                new Incident.Window(instant(rs, "window_start"), instant(rs, "window_end")),
                new Incident.Window(instant(rs, "baseline_start"), instant(rs, "baseline_end")));
    }

    public Optional<Incident> incident(String id) {
        return db.sql("select * from incident where id = :id").param("id", id).query((rs, n) -> incident(rs)).optional();
    }

    /** Поздние алерты инцидента: пришли в ту же группу после его создания. */
    public List<Alert> lateAlerts(String id) {
        List<Alert> all = alerts(id, true);
        return all.subList(alerts(id, false).size(), all.size());
    }

    public List<Incident> incidentsSince(Instant from) {
        return db.sql("select * from incident where t_run >= :t order by t_run").param("t", ts(from))
                .query((rs, n) -> incident(rs)).list();
    }

    public long openIncidents() {
        return db.sql("select count(*) from incident where resolved_at is null and group_key is not null").query(Long.class).single();
    }

    public void logWebhook(Instant received, String groupKey, String status, String incidentId, Object payload) {
        db.sql("""
                insert into webhook_event (received_at, group_key, status, incident_id, payload)
                values (:t, :g, :s, :inc, cast(:p as jsonb))""")
                .param("t", ts(received)).param("g", groupKey).param("s", status).param("inc", incidentId).param("p", js(payload)).update();
    }

    // ---------------------------------------------------------------- запуски

    public void saveRun(RunProtocol p) {
        tx.executeWithoutResult(s -> insertRun(p));
    }

    @SuppressWarnings("unchecked")
    private void insertRun(RunProtocol p) {
        db.sql("""
                insert into run (id, incident_id, strategy, series, model, prompt_version, limits, disabled_sources, topology, started_at,
                    stop_reason, error, input_tokens, cached_input_tokens, output_tokens, llm_requests, timing, context, missing)
                values (:id, :inc, :strategy, :series, :model, :prompt, cast(:limits as jsonb), :disabled, :topology, :started,
                    :stop, :error, :in, :cached, :out, :requests, cast(:timing as jsonb), cast(:context as jsonb), :missing)""")
                .param("id", p.runId).param("inc", p.incident.id()).param("strategy", p.strategy).param("series", p.series)
                .param("model", p.model).param("prompt", p.promptVersion).param("limits", js(p.limits))
                .param("disabled", p.conditions.disabledSources().toArray(String[]::new)).param("topology", p.conditions.topology())
                .param("started", ts(Instant.parse(p.startedAt))).param("stop", p.stopReason).param("error", text(p.error))
                .param("in", p.usage.get("input_tokens").longValue()).param("cached", p.usage.get("cached_input_tokens").longValue())
                .param("out", p.usage.get("output_tokens").longValue()).param("requests", p.usage.get("llm_requests").intValue())
                .param("timing", js(p.timing)).param("context", js(p.context))
                .param("missing", p.answer == null ? null
                        : ((List<Object>) p.answer.getOrDefault("missing", List.of())).stream().map(x -> text(String.valueOf(x))).toArray(String[]::new))
                .update();
        for (Map<String, Object> st : p.steps) {
            Map<String, Object> details = new LinkedHashMap<>(st);
            int step = ((Number) details.remove("step")).intValue();
            Object in = details.remove("input_tokens"), out = details.remove("output_tokens");
            List<Map<String, Object>> hyps = (List<Map<String, Object>>) details.remove("hypotheses");
            db.sql("""
                    insert into run_step (run_id, step, input_tokens, output_tokens, details)
                    values (:run, :step, :in, :out, cast(:d as jsonb))""")
                    .param("run", p.runId).param("step", step).param("in", num(in)).param("out", num(out)).param("d", js(details)).update();
            if (hyps != null) {
                insertHypotheses(p.runId, step, hyps, null);
            }
        }
        int pos = 1;
        for (Map<String, Object> c : p.calls) {
            Map<String, Object> d = new LinkedHashMap<>(c);
            db.sql("""
                    insert into tool_call (run_id, position, ref, step, tool, args, ok, seconds, result, details)
                    values (:run, :pos, :ref, :step, :tool, cast(:args as jsonb), :ok, :seconds, :result, cast(:d as jsonb))""")
                    .param("run", p.runId).param("pos", pos++).param("ref", d.remove("id")).param("step", d.remove("step"))
                    .param("tool", d.remove("tool")).param("args", js(d.remove("args"))).param("ok", d.remove("ok"))
                    .param("seconds", d.remove("seconds")).param("result", text((String) d.remove("result"))).param("d", js(d)).update();
        }
        if (p.answer != null) {
            insertHypotheses(p.runId, null, (List<Map<String, Object>>) p.answer.getOrDefault("hypotheses", List.of()), p.refCheck);
        }
        if (p.evaluation != null) {
            Map<String, Object> e = p.evaluation;
            db.sql("""
                    insert into evaluation (run_id, scenario, split, truth_services, truth_cause, hit_at_1, hit_at_3, truth_rank, cause_at_1, by_step)
                    values (:run, :sc, :split, :ts, :tc, :h1, :h3, :rank, :c1, cast(:steps as jsonb))""")
                    .param("run", p.runId).param("sc", p.scenario).param("split", e.get("split"))
                    .param("ts", ((List<String>) e.get("truth_services")).toArray(String[]::new)).param("tc", e.get("truth_cause"))
                    .param("h1", e.get("hit_at_1")).param("h3", e.get("hit_at_3")).param("rank", e.get("truth_rank"))
                    .param("c1", e.get("cause_at_1")).param("steps", js(e.get("by_step"))).update();
        }
    }

    /** @param marks отметки RefChecker по гипотезам; null — ссылки не проверялись */
    @SuppressWarnings("unchecked")
    private void insertHypotheses(String runId, Integer step, List<Map<String, Object>> hyps, List<Map<String, Object>> marks) {
        for (int i = 0; i < hyps.size(); i++) {
            Map<String, Object> h = hyps.get(i);
            long id = db.sql("""
                    insert into hypothesis (run_id, step, rank, service, cause_group, subtype, explanation)
                    values (:run, :step, :rank, :service, :cause, :subtype, :expl) returning id""")
                    .param("run", runId).param("step", step).param("rank", i + 1).param("service", text(String.valueOf(h.get("service"))))
                    .param("cause", h.get("cause_group")).param("subtype", text((String) h.get("subtype")))
                    .param("expl", text((String) h.get("explanation"))).query(Long.class).single();
            List<Map<String, Object>> items = marks == null || i >= marks.size() ? List.of()
                    : (List<Map<String, Object>>) marks.get(i).getOrDefault("items", List.of());
            int at = insertRefs(id, null, (List<String>) h.getOrDefault("evidence", List.of()), items, 0);
            int pos = 1;
            for (Map<String, Object> r : (List<Map<String, Object>>) h.getOrDefault("recommendations", List.of())) {
                long rec = db.sql("""
                        insert into recommendation (hypothesis_id, position, kind, action) values (:h, :pos, :kind, :action) returning id""")
                        .param("h", id).param("pos", pos++).param("kind", r.get("kind")).param("action", text((String) r.get("action")))
                        .query(Long.class).single();
                at = insertRefs(id, rec, (List<String>) r.getOrDefault("evidence", List.of()), items, at);
            }
        }
    }

    private int insertRefs(long hypothesis, Long recommendation, List<String> refs, List<Map<String, Object>> items, int at) {
        for (String ref : refs) {
            Map<String, Object> m = at < items.size() ? items.get(at) : Map.of();
            db.sql("""
                    insert into evidence (hypothesis_id, recommendation_id, position, ref, ref_exists, on_topic)
                    values (:h, :r, :pos, :ref, :ex, :topic)""")
                    .param("h", hypothesis).param("r", recommendation).param("pos", ++at).param("ref", text(ref))
                    .param("ex", m.get("exists")).param("topic", m.get("on_topic")).update();
        }
        return at;
    }

    /** Протокол целиком, собранный из таблиц. У гипотез итогового ответа есть {@code id} — по нему ставится оценка. */
    public Optional<RunProtocol> run(String id) {
        Optional<RunProtocol> found = db.sql("select * from run where id = :id").param("id", id).query((rs, n) -> {
            RunProtocol p = new RunProtocol();
            p.runId = rs.getString("id");
            p.incident = new Incident(rs.getString("incident_id"), List.of(), null, null, null, null);
            p.strategy = rs.getString("strategy");
            p.series = rs.getString("series");
            p.model = rs.getString("model");
            p.promptVersion = rs.getString("prompt_version");
            String limits = rs.getString("limits");
            p.limits = limits == null ? null : json.readValue(limits, RcaProperties.Limits.class);
            p.conditions = new RunConditions(texts(rs, "disabled_sources"), rs.getString("topology"));
            p.startedAt = instant(rs, "started_at").toString();
            p.stopReason = rs.getString("stop_reason");
            p.error = rs.getString("error");
            p.usage.put("input_tokens", rs.getLong("input_tokens"));
            p.usage.put("cached_input_tokens", rs.getLong("cached_input_tokens"));
            p.usage.put("output_tokens", rs.getLong("output_tokens"));
            p.usage.put("llm_requests", rs.getInt("llm_requests"));
            map(rs.getString("timing")).forEach((k, v) -> p.timing.put(k, ((Number) v).doubleValue()));
            String ctx = rs.getString("context");
            p.context = ctx == null ? null : map(ctx);
            List<String> missing = texts(rs, "missing");
            if (missing != null) {
                p.answer = new LinkedHashMap<>(Map.of("missing", missing));
            }
            return p;
        }).optional();
        found.ifPresent(this::fill);
        return found;
    }

    private void fill(RunProtocol p) {
        p.incident = incident(p.incident.id()).orElseThrow();
        Map<Integer, List<Map<String, Object>>> hyps = hypotheses(p.runId);
        p.steps.addAll(db.sql("select * from run_step where run_id = :r order by step").param("r", p.runId).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("step", rs.getInt("step"));
            m.put("input_tokens", rs.getLong("input_tokens"));
            m.put("output_tokens", rs.getLong("output_tokens"));
            m.putAll(map(rs.getString("details")));
            if (hyps.containsKey(rs.getInt("step"))) {
                m.put("hypotheses", hyps.get(rs.getInt("step")));
            }
            return m;
        }).list());
        p.calls.addAll(db.sql("select * from tool_call where run_id = :r order by position").param("r", p.runId).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("ref"));
            if (rs.getObject("step") != null) {
                m.put("step", rs.getInt("step"));
            }
            m.put("tool", rs.getString("tool"));
            m.put("args", rs.getString("args") == null ? null : json.readValue(rs.getString("args"), Object.class));
            m.put("ok", rs.getBoolean("ok"));
            m.put("seconds", rs.getObject("seconds"));
            m.putAll(map(rs.getString("details")));
            if (rs.getString("result") != null) {
                m.put("result", rs.getString("result"));
            }
            return m;
        }).list());
        if (p.answer != null) {
            List<Map<String, Object>> fin = hyps.getOrDefault(null, List.of());
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("hypotheses", fin);
            answer.put("missing", p.answer.get("missing"));
            p.answer = answer;
            p.refCheck = refCheck(p.runId);
        }
        db.sql("select * from evaluation where run_id = :r").param("r", p.runId).query((rs, n) -> {
            p.scenario = rs.getString("scenario");
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("scenario", p.scenario);
            e.put("split", rs.getString("split"));
            e.put("truth_services", texts(rs, "truth_services"));
            e.put("truth_cause", rs.getString("truth_cause"));
            e.put("answer_services", hyps.getOrDefault(null, List.of()).stream().map(h -> h.get("service")).toList());
            e.put("answer_cause_1", hyps.getOrDefault(null, List.of()).stream().findFirst().map(h -> h.get("cause_group")).orElse(null));
            e.put("hit_at_1", rs.getBoolean("hit_at_1"));
            e.put("hit_at_3", rs.getBoolean("hit_at_3"));
            e.put("truth_rank", rs.getObject("truth_rank"));
            e.put("cause_at_1", rs.getObject("cause_at_1"));
            if (rs.getString("by_step") != null) {
                e.put("by_step", json.readValue(rs.getString("by_step"), LIST));
            }
            return e;
        }).optional().ifPresent(e -> p.evaluation = e);
    }

    private record Ref(Long recommendation, String ref) {
    }

    /** Шаг (null — итоговый ответ) → гипотезы по порядку. */
    private Map<Integer, List<Map<String, Object>>> hypotheses(String runId) {
        Map<Long, List<Ref>> refs = new LinkedHashMap<>();
        db.sql("""
                select e.hypothesis_id, e.recommendation_id, e.ref from evidence e join hypothesis h on h.id = e.hypothesis_id
                where h.run_id = :r order by e.hypothesis_id, e.position""").param("r", runId)
                .query((rs, n) -> refs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                        .add(new Ref(rs.getObject(2) == null ? null : rs.getLong(2), rs.getString(3)))).list();
        Map<Long, List<Map<String, Object>>> recs = new LinkedHashMap<>();
        db.sql("""
                select r.* from recommendation r join hypothesis h on h.id = r.hypothesis_id
                where h.run_id = :r order by r.hypothesis_id, r.position""").param("r", runId).query((rs, n) -> {
                    long id = rs.getLong("id"), h = rs.getLong("hypothesis_id");
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("kind", rs.getString("kind"));
                    m.put("action", rs.getString("action"));
                    m.put("evidence", refs.getOrDefault(h, List.of()).stream()
                            .filter(x -> x.recommendation() != null && x.recommendation() == id).map(Ref::ref).toList());
                    return recs.computeIfAbsent(h, k -> new ArrayList<>()).add(m);
                }).list();
        Map<Integer, List<Map<String, Object>>> out = new java.util.HashMap<>();
        db.sql("select * from hypothesis where run_id = :r order by step nulls first, rank").param("r", runId).query((rs, n) -> {
            long id = rs.getLong("id");
            Integer step = (Integer) rs.getObject("step");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("service", rs.getString("service"));
            m.put("cause_group", rs.getString("cause_group"));
            m.put("subtype", rs.getString("subtype"));
            m.put("explanation", rs.getString("explanation"));
            m.put("evidence", refs.getOrDefault(id, List.of()).stream().filter(x -> x.recommendation() == null).map(Ref::ref).toList());
            if (step == null) {
                m.put("recommendations", recs.getOrDefault(id, List.of()));
            } else {
                m.remove("explanation"); // у гипотез шага её нет
            }
            return out.computeIfAbsent(step, k -> new ArrayList<>()).add(m);
        }).list();
        return out;
    }

    private List<Map<String, Object>> refCheck(String runId) {
        return db.sql("""
                select h.rank, count(e.ref_exists) as refs, count(*) filter (where e.ref_exists) as exist,
                    count(*) filter (where e.on_topic) as topic,
                    coalesce(array_agg(distinct e.ref) filter (where not e.ref_exists), '{}') as unknown
                from hypothesis h left join evidence e on e.hypothesis_id = h.id
                where h.run_id = :r and h.step is null group by h.rank order by h.rank""").param("r", runId).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("hypothesis", rs.getInt("rank"));
                    m.put("refs", rs.getInt("refs"));
                    m.put("exist", rs.getInt("exist"));
                    m.put("on_topic", rs.getInt("topic"));
                    m.put("unknown", texts(rs, "unknown"));
                    return m;
                }).list();
    }

    /** Строки сводки по запускам. Фильтр null — не ограничивает. */
    public List<Map<String, Object>> runs(String incident, String scenario, String strategy, String series) {
        return db.sql("""
                select r.id, r.incident_id, r.strategy, r.series, r.model, r.disabled_sources, r.topology, r.started_at, r.stop_reason, r.error,
                    r.input_tokens, r.output_tokens, r.llm_requests, (r.timing ->> 'total_seconds')::float8 as seconds,
                    v.scenario, v.split, v.hit_at_1, v.hit_at_3, v.cause_at_1, v.truth_services, v.truth_cause, v.by_step,
                    (select array_agg(h.service order by h.rank) from hypothesis h where h.run_id = r.id and h.step is null) as services,
                    (select h.cause_group from hypothesis h where h.run_id = r.id and h.step is null and h.rank = 1) as cause,
                    (select count(e.ref_exists) from evidence e join hypothesis h on h.id = e.hypothesis_id where h.run_id = r.id and h.step is null) as refs,
                    (select count(*) from evidence e join hypothesis h on h.id = e.hypothesis_id where h.run_id = r.id and h.step is null and e.ref_exists) as refs_exist,
                    (select count(*) from evidence e join hypothesis h on h.id = e.hypothesis_id where h.run_id = r.id and h.step is null and e.on_topic) as refs_topic
                from run r left join evaluation v on v.run_id = r.id
                where (cast(:inc as text) is null or r.incident_id = :inc) and (cast(:sc as text) is null or v.scenario = :sc)
                    and (cast(:st as text) is null or r.strategy = :st) and (cast(:ser as text) is null or r.series = :ser)
                order by r.started_at, r.id""")
                .param("inc", incident).param("sc", scenario).param("st", strategy).param("ser", series).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("run_id", rs.getString("id"));
                    m.put("incident", rs.getString("incident_id"));
                    m.put("scenario", rs.getString("scenario"));
                    m.put("split", rs.getString("split"));
                    m.put("strategy", rs.getString("strategy"));
                    m.put("series", rs.getString("series"));
                    m.put("model", rs.getString("model"));
                    m.put("disabled_sources", texts(rs, "disabled_sources"));
                    m.put("topology", rs.getString("topology"));
                    m.put("started_at", instant(rs, "started_at").toString());
                    m.put("stop_reason", rs.getString("stop_reason"));
                    m.put("error", rs.getString("error"));
                    m.put("services", texts(rs, "services"));
                    m.put("cause", rs.getString("cause"));
                    m.put("truth_services", texts(rs, "truth_services"));
                    m.put("truth_cause", rs.getString("truth_cause"));
                    m.put("hit_at_1", rs.getObject("hit_at_1"));
                    m.put("hit_at_3", rs.getObject("hit_at_3"));
                    m.put("cause_at_1", rs.getObject("cause_at_1"));
                    m.put("by_step", rs.getString("by_step") == null ? null : json.readValue(rs.getString("by_step"), LIST));
                    m.put("input_tokens", rs.getLong("input_tokens"));
                    m.put("output_tokens", rs.getLong("output_tokens"));
                    m.put("llm_requests", rs.getInt("llm_requests"));
                    m.put("seconds", rs.getObject("seconds"));
                    m.put("refs", rs.getInt("refs"));
                    m.put("refs_exist", rs.getInt("refs_exist"));
                    m.put("refs_on_topic", rs.getInt("refs_topic"));
                    return m;
                }).list();
    }

    // ---------------------------------------------------------------- оценка инженера

    /**
     * Оценка гипотезы инженером. Все поля, кроме имени, можно не заполнять.
     *
     * @param evidenceSupports данные подтверждают вывод — уровень 3 проверки ссылок (docs/4.4, раздел 4)
     * @param recommendationScore 0 — не туда, 1 — полезная проверка, 2 — подходящее действие (docs/4.8, раздел 2)
     */
    public record Review(String engineer, Boolean causeCorrect, Boolean evidenceSupports, Integer recommendationScore, String comment) {
    }

    /** @return false — такой гипотезы нет или она промежуточная (оценивается только итоговый ответ) */
    public boolean saveReview(long hypothesisId, Review r) {
        return db.sql("""
                insert into review (hypothesis_id, engineer, cause_correct, evidence_supports, recommendation_score, comment)
                select h.id, :eng, :cause, :ev, :score, :comment from hypothesis h where h.id = :h and h.step is null
                on conflict (hypothesis_id, engineer) do update set cause_correct = excluded.cause_correct,
                    evidence_supports = excluded.evidence_supports, recommendation_score = excluded.recommendation_score,
                    comment = excluded.comment, created_at = now()""")
                .param("h", hypothesisId).param("eng", r.engineer()).param("cause", r.causeCorrect()).param("ev", r.evidenceSupports())
                .param("score", r.recommendationScore()).param("comment", r.comment()).update() > 0;
    }

    public List<Map<String, Object>> reviews(String runId) {
        return db.sql("""
                select h.rank, h.service, v.* from review v join hypothesis h on h.id = v.hypothesis_id
                where h.run_id = :r order by h.rank, v.engineer""").param("r", runId).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("hypothesis_id", rs.getLong("hypothesis_id"));
                    m.put("rank", rs.getInt("rank"));
                    m.put("service", rs.getString("service"));
                    m.put("engineer", rs.getString("engineer"));
                    m.put("cause_correct", rs.getObject("cause_correct"));
                    m.put("evidence_supports", rs.getObject("evidence_supports"));
                    m.put("recommendation_score", rs.getObject("recommendation_score"));
                    m.put("comment", rs.getString("comment"));
                    m.put("created_at", instant(rs, "created_at").toString());
                    return m;
                }).list();
    }

    // ---------------------------------------------------------------- преобразования

    private String js(Object v) {
        // PostgreSQL не хранит \u0000 в jsonb, а в строках логов он бывает.
        return v == null ? null : NUL.matcher(json.writeValueAsString(v)).replaceAll("$1");
    }

    private static String text(String s) {
        return s == null ? null : s.replace("\u0000", "");
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    private Map<String, Object> map(String s) {
        return json.readValue(s, MAP);
    }

    private Map<String, String> strings(String s) {
        return json.readValue(s, new TypeReference<Map<String, String>>() {
        });
    }

    private static List<String> texts(ResultSet rs, String column) throws SQLException {
        java.sql.Array a = rs.getArray(column);
        return a == null ? null : Arrays.asList((String[]) a.getArray());
    }

    private static OffsetDateTime ts(Instant t) {
        return t.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
