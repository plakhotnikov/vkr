package ru.vkr.rca.app.api;

import java.util.List;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.ReviewsApi;
import ru.vkr.rca.app.api.generated.model.Acknowledgement;
import ru.vkr.rca.app.api.generated.model.Review;
import ru.vkr.rca.app.api.generated.model.ReviewRequest;
import ru.vkr.rca.app.application.ReviewService;

@RestController
class ReviewController implements ReviewsApi {

    private final ReviewService reviews;
    private final ReviewApiMapper mapper;

    ReviewController(ReviewService reviews, ReviewApiMapper mapper) {
        this.reviews = reviews;
        this.mapper = mapper;
    }

    @Override
    public List<Review> listReviews(String id) {
        return mapper.reviews(reviews.findByRun(id));
    }

    @Override
    public Acknowledgement saveReview(Long id, ReviewRequest request) {
        reviews.save(id, mapper.review(request));
        return new Acknowledgement(true);
    }
}
