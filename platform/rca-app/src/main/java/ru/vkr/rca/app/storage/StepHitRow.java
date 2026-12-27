package ru.vkr.rca.app.storage;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Элемент колонки evaluation.by_step. */
record StepHitRow(int step, @JsonProperty("hit_at_1") boolean hitAt1, @JsonProperty("hit_at_3") boolean hitAt3) {
}
