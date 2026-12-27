package ru.vkr.rca.app.domain.run;

/** Секунды: ожидание LLM, сбор данных, всего. */
public record RunTiming(double llmSeconds, double toolsSeconds, double totalSeconds) {
}
