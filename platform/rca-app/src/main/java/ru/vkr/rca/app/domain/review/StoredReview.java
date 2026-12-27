package ru.vkr.rca.app.domain.review;

import java.time.Instant;

/** Сохранённая оценка и гипотеза, к которой она относится. */
public record StoredReview(long hypothesisId, int rank, String service, Review review, Instant createdAt) {
}
