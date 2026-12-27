package ru.vkr.rca.app.storage;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import ru.vkr.rca.app.domain.review.Review;
import ru.vkr.rca.app.domain.review.StoredReview;

/** Оценки гипотез инженерами. */
@Repository
public class ReviewRepository {

    private final JdbcClient db;

    ReviewRepository(JdbcClient db) {
        this.db = db;
    }

    /** @return false — такой гипотезы нет или она промежуточная (оценивается только итоговый ответ) */
    public boolean save(long hypothesisId, Review review) {
        return db.sql("""
                insert into review (hypothesis_id, engineer, cause_correct, evidence_supports, recommendation_score, comment)
                select h.id, :engineer, :cause, :evidence, :score, :comment from hypothesis h where h.id = :hypothesis and h.step is null
                on conflict (hypothesis_id, engineer) do update set cause_correct = excluded.cause_correct,
                    evidence_supports = excluded.evidence_supports, recommendation_score = excluded.recommendation_score,
                    comment = excluded.comment, created_at = now()""")
                .param("hypothesis", hypothesisId).param("engineer", Columns.text(review.engineer())).param("cause", review.causeCorrect())
                .param("evidence", review.evidenceSupports()).param("score", review.recommendationScore())
                .param("comment", Columns.text(review.comment())).update() > 0;
    }

    public List<StoredReview> findByRun(String runId) {
        return db.sql("""
                select h.rank, h.service, v.* from review v join hypothesis h on h.id = v.hypothesis_id
                where h.run_id = :run order by h.rank, v.engineer""").param("run", runId)
                .query((row, n) -> new StoredReview(row.getLong("hypothesis_id"), row.getInt("rank"), row.getString("service"),
                        new Review(row.getString("engineer"), row.getObject("cause_correct", Boolean.class),
                                row.getObject("evidence_supports", Boolean.class), row.getObject("recommendation_score", Integer.class),
                                row.getString("comment")),
                        Columns.time(row, "created_at")))
                .list();
    }
}
