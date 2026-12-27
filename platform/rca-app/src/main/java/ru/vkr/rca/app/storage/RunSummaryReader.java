package ru.vkr.rca.app.storage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;

import ru.vkr.rca.app.domain.run.RecordedConditions;
import ru.vkr.rca.app.domain.run.RunFilter;
import ru.vkr.rca.app.domain.run.RunSummary;
import ru.vkr.rca.app.domain.run.StopReason;

/** Сводка: строка на запуск одним запросом. По ней stand/summarize.py строит таблицы. */
@Repository
public class RunSummaryReader {

    private static final TypeReference<List<StepHitRow>> STEP_HITS = new TypeReference<>() {
    };

    private static final String QUERY = """
            select r.id, r.incident_id, r.strategy, r.series, r.model, r.disabled_sources, r.topology, r.started_at, r.stop_reason, r.error,
                r.error_code, r.input_tokens, r.output_tokens, r.llm_requests, (r.timing ->> 'total_seconds')::float8 as seconds,
                v.scenario, v.split, v.hit_at_1, v.hit_at_3, v.cause_at_1, v.truth_services, v.truth_cause, v.by_step,
                a.services, a.cause, coalesce(e.refs, 0) as refs, coalesce(e.refs_exist, 0) as refs_exist,
                coalesce(e.refs_on_topic, 0) as refs_on_topic
            from run r
                left join evaluation v on v.run_id = r.id
                left join lateral (
                    select array_agg(h.service order by h.rank) as services, min(h.cause_group) filter (where h.rank = 1) as cause
                    from hypothesis h where h.run_id = r.id and h.step is null) a on true
                left join lateral (
                    select count(e.ref_exists) as refs, count(*) filter (where e.ref_exists) as refs_exist,
                        count(*) filter (where e.on_topic) as refs_on_topic
                    from evidence e join hypothesis h on h.id = e.hypothesis_id where h.run_id = r.id and h.step is null) e on true
            where (cast(:incident as text) is null or r.incident_id = :incident) and (cast(:scenario as text) is null or v.scenario = :scenario)
                and (cast(:strategy as text) is null or r.strategy = :strategy) and (cast(:series as text) is null or r.series = :series)
            order by r.started_at, r.id""";

    private final JdbcClient db;
    private final Columns columns;
    private final RowMapper mapper;

    RunSummaryReader(JdbcClient db, Columns columns, RowMapper mapper) {
        this.db = db;
        this.columns = columns;
        this.mapper = mapper;
    }

    public List<RunSummary> find(RunFilter filter) {
        return db.sql(QUERY).param("incident", filter.incident()).param("scenario", filter.scenario()).param("strategy", filter.strategy())
                .param("series", filter.series()).query((row, n) -> summary(row)).list();
    }

    private RunSummary summary(ResultSet row) throws SQLException {
        return new RunSummary(row.getString("id"), row.getString("incident_id"), row.getString("scenario"), row.getString("split"),
                row.getString("strategy"), row.getString("series"), row.getString("model"),
                new RecordedConditions(Columns.texts(row, "disabled_sources"), row.getString("topology")), Columns.time(row, "started_at"),
                StopReason.of(row.getString("stop_reason")), RowMapper.error(row.getString("error_code"), row.getString("error")),
                Columns.texts(row, "services"), row.getString("cause"), Columns.texts(row, "truth_services"), row.getString("truth_cause"),
                row.getObject("hit_at_1", Boolean.class), row.getObject("hit_at_3", Boolean.class), row.getObject("cause_at_1", Boolean.class),
                mapper.stepHits(columns.fromJson(row.getString("by_step"), STEP_HITS)), row.getLong("input_tokens"),
                row.getLong("output_tokens"), row.getInt("llm_requests"), row.getObject("seconds", Double.class), row.getInt("refs"),
                row.getInt("refs_exist"), row.getInt("refs_on_topic"));
    }
}
