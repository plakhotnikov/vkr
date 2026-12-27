package ru.vkr.rca.app.api;

import java.util.List;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import ru.vkr.rca.app.api.generated.model.Review;
import ru.vkr.rca.app.api.generated.model.ReviewRequest;
import ru.vkr.rca.app.domain.review.StoredReview;

/** Оценки инженера ↔ модели API. */
@Mapper
interface ReviewApiMapper {

    ru.vkr.rca.app.domain.review.Review review(ReviewRequest request);

    List<Review> reviews(List<StoredReview> reviews);

    @Mapping(target = ".", source = "review")
    Review review(StoredReview review);
}
