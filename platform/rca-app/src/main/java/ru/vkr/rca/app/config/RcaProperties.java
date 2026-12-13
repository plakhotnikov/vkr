package ru.vkr.rca.app.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки приложения.
 *
 * @param runsDir куда писать инциденты и протоколы запусков
 * @param autoInvestigate запускать расследование сразу по webhook
 * @param before Δ_before — сколько захватить до начала инцидента
 * @param base Δ_base — длина базового окна B
 */
@ConfigurationProperties("vkr.rca")
public record RcaProperties(String runsDir, boolean autoInvestigate, Duration before, Duration base, Llm llm, Limits limits) {

    /**
     * OpenAI-совместимый API: OpenAI напрямую или общий LLM-прокси (LiteLLM), решение 20.
     * {@code temperature} — только если модель позволяет: у gpt-5.4-mini лишь при reasoning_effort=none.
     */
    public record Llm(String baseUrl, String apiKey, String model, String reasoningEffort, Double temperature, Duration timeout) {
    }

    /** β = (T_max, N_max, C_max) и параметры остановки (docs/4.2 раздел 6, docs/4.4 раздел 5). */
    public record Limits(int maxSteps, long maxInputTokens, Duration maxTime, long reserveTokens, int stallSteps,
            int maxOutputTokens) {
    }
}
