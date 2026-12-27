package ru.vkr.rca.app.domain.evaluation;

/** Попадание гипотез H_k после шага k — точка кривой S5 (docs/4.8, раздел 7). */
public record StepHit(int step, boolean hitAt1, boolean hitAt3) {
}
