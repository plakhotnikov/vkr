package ru.vkr.rca.app.application;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ru.vkr.rca.app.application.error.NotFoundException;
import ru.vkr.rca.app.domain.review.Review;
import ru.vkr.rca.app.domain.review.StoredReview;
import ru.vkr.rca.app.storage.ReviewRepository;

/** Оценка гипотез инженером. */
@Service
public class ReviewService {

    private final ReviewRepository reviews;

    ReviewService(ReviewRepository reviews) {
        this.reviews = reviews;
    }

    /** Повторная оценка того же инженера заменяет прежнюю. */
    @Transactional
    public void save(long hypothesisId, Review review) {
        if (!reviews.save(hypothesisId, review)) {
            throw new NotFoundException("итоговой гипотезы", hypothesisId);
        }
    }

    @Transactional(readOnly = true)
    public List<StoredReview> findByRun(String runId) {
        return reviews.findByRun(runId);
    }
}
