package ru.vkr.rca.app.storage;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** Колонка run.timing. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record TimingRow(double llmSeconds, double toolsSeconds, double totalSeconds) {
}
