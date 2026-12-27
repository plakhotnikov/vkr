package ru.vkr.rca.app.storage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.answer.Recommendation;
import ru.vkr.rca.app.domain.answer.RecommendationKind;
import ru.vkr.rca.app.domain.answer.ReferenceCheck;
import ru.vkr.rca.app.domain.answer.ReferenceMark;

/** Гипотезы запуска со ссылками и рекомендациями: таблицы hypothesis, recommendation, evidence. */
@Component
class HypothesisTable {

    /** Гипотезы запуска. @param byStep номер шага → гипотезы; у запусков без шагов пусто */
    record RunHypotheses(List<Hypothesis> answer, Map<Integer, List<Hypothesis>> byStep) {
    }

    private record EvidenceRow(long hypothesisId, Long recommendationId, String ref) {
    }

    private record RecommendationRow(long id, long hypothesisId, String kind, String action) {
    }

    private record HypothesisRow(long id, Integer step, String service, String causeGroup, String subtype, String explanation) {
    }

    private final JdbcClient db;

    HypothesisTable(JdbcClient db) {
        this.db = db;
    }

    /**
     * @param step null — итоговый ответ
     * @param checks проверка ссылок по гипотезам; null — ссылки не проверялись
     */
    void insert(String runId, Integer step, List<Hypothesis> hypotheses, List<ReferenceCheck> checks) {
        for (int i = 0; i < hypotheses.size(); i++) {
            Hypothesis hypothesis = hypotheses.get(i);
            long id = db.sql("""
                    insert into hypothesis (run_id, step, rank, service, cause_group, subtype, explanation)
                    values (:run, :step, :rank, :service, :cause, :subtype, :explanation) returning id""")
                    .param("run", runId).param("step", step).param("rank", i + 1).param("service", Columns.text(hypothesis.service()))
                    .param("cause", Columns.text(hypothesis.causeGroup())).param("subtype", Columns.text(hypothesis.subtype()))
                    .param("explanation", Columns.text(hypothesis.explanation())).query(Long.class).single();
            List<ReferenceMark> marks = checks == null ? List.of() : checks.get(i).items();
            int position = insertEvidence(id, null, hypothesis.evidence(), marks, 0);
            List<Recommendation> recommendations = hypothesis.recommendations() == null ? List.of() : hypothesis.recommendations();
            for (int r = 0; r < recommendations.size(); r++) {
                Recommendation recommendation = recommendations.get(r);
                long recommendationId = db.sql("""
                        insert into recommendation (hypothesis_id, position, kind, action)
                        values (:hypothesis, :position, :kind, :action) returning id""")
                        .param("hypothesis", id).param("position", r + 1).param("kind", recommendation.kind().code())
                        .param("action", Columns.text(recommendation.action())).query(Long.class).single();
                position = insertEvidence(id, recommendationId, recommendation.evidence(), marks, position);
            }
        }
    }

    /**
     * @param marks отметки всех ссылок гипотезы в порядке {@link Hypothesis#references()}; пусто — не проверялись
     * @param position сколько ссылок уже записано
     * @return сколько записано теперь
     */
    private int insertEvidence(long hypothesisId, Long recommendationId, List<String> refs, List<ReferenceMark> marks, int position) {
        int written = position;
        for (String ref : refs) {
            ReferenceMark mark = marks.isEmpty() ? null : marks.get(written);
            db.sql("""
                    insert into evidence (hypothesis_id, recommendation_id, position, ref, ref_exists, on_topic)
                    values (:hypothesis, :recommendation, :position, :ref, :exists, :topic)""")
                    .param("hypothesis", hypothesisId).param("recommendation", recommendationId).param("position", ++written)
                    .param("ref", Columns.text(ref)).param("exists", mark == null ? null : mark.exists())
                    .param("topic", mark == null ? null : mark.onTopic()).update();
        }
        return written;
    }

    RunHypotheses read(String runId) {
        List<EvidenceRow> evidence = db.sql("""
                select e.hypothesis_id, e.recommendation_id, e.ref from evidence e join hypothesis h on h.id = e.hypothesis_id
                where h.run_id = :run order by e.hypothesis_id, e.position""").param("run", runId)
                .query((row, n) -> new EvidenceRow(row.getLong("hypothesis_id"), row.getObject("recommendation_id", Long.class), row.getString("ref")))
                .list();
        List<RecommendationRow> recommendations = db.sql("""
                select r.* from recommendation r join hypothesis h on h.id = r.hypothesis_id
                where h.run_id = :run order by r.hypothesis_id, r.position""").param("run", runId)
                .query((row, n) -> new RecommendationRow(row.getLong("id"), row.getLong("hypothesis_id"), row.getString("kind"), row.getString("action")))
                .list();
        List<Hypothesis> answer = new ArrayList<>();
        Map<Integer, List<Hypothesis>> byStep = new HashMap<>();
        db.sql("select * from hypothesis where run_id = :run order by step nulls first, rank").param("run", runId)
                .query((row, n) -> new HypothesisRow(row.getLong("id"), row.getObject("step", Integer.class), row.getString("service"),
                        row.getString("cause_group"), row.getString("subtype"), row.getString("explanation")))
                .list().forEach(row -> (row.step() == null ? answer : byStep.computeIfAbsent(row.step(), step -> new ArrayList<>()))
                        .add(hypothesis(row, evidence, recommendations)));
        return new RunHypotheses(answer, byStep);
    }

    private static Hypothesis hypothesis(HypothesisRow row, List<EvidenceRow> evidence, List<RecommendationRow> recommendations) {
        List<EvidenceRow> own = evidence.stream().filter(e -> e.hypothesisId() == row.id()).toList();
        List<Recommendation> advice = row.step() != null ? null : recommendations.stream().filter(r -> r.hypothesisId() == row.id())
                .map(r -> new Recommendation(RecommendationKind.of(r.kind()), r.action(), refs(own, r.id()))).toList();
        return new Hypothesis(row.id(), row.service(), row.causeGroup(), row.subtype(), row.explanation(), refs(own, null), advice);
    }

    private static List<String> refs(List<EvidenceRow> evidence, Long recommendationId) {
        return evidence.stream().filter(e -> Objects.equals(e.recommendationId(), recommendationId)).map(EvidenceRow::ref).toList();
    }

    /** Итоги проверки ссылок ответа, собранные по отметкам. */
    List<ReferenceCheck> readChecks(String runId) {
        return db.sql("""
                select h.rank, count(e.ref_exists) as refs, count(*) filter (where e.ref_exists) as refs_exist,
                    count(*) filter (where e.on_topic) as refs_on_topic,
                    coalesce(array_agg(distinct e.ref) filter (where not e.ref_exists), '{}') as unknown
                from hypothesis h left join evidence e on e.hypothesis_id = h.id
                where h.run_id = :run and h.step is null group by h.rank order by h.rank""").param("run", runId)
                .query((row, n) -> new ReferenceCheck(row.getInt("rank"), row.getInt("refs"), row.getInt("refs_exist"), row.getInt("refs_on_topic"),
                        Columns.texts(row, "unknown"), null))
                .list();
    }
}
