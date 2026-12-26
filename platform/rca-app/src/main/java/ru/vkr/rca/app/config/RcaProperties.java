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
public record RcaProperties(String runsDir, String scenariosDir, boolean autoInvestigate, String autoStrategy, Duration before,
        Duration base, Llm llm, Limits limits, OneShot oneShot) {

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

    /**
     * Однократные стратегии S1, S3, S4 (docs/4.4, разделы 1–3). Настройки отбора подозреваемых
     * подбираются на тренировочных сценариях (docs/4.8, раздел 4).
     *
     * @param maxInputTokens C_max по умолчанию — лимит входных токенов единственного запроса
     * @param aliases виртуальные вершины графа → сервисы K8s (решение 47)
     * @param ignoreServices служебные вершины, не бывают подозреваемыми
     * @param edgeLimit сколько рёбер между кандидатами класть в обязательную часть
     */
    public record OneShot(int dDown, int dUp, double gamma, double delta, int topK, double noGraphThreshold, double k8sStrong,
            long maxInputTokens, int maxOutputTokens, java.util.Map<String, String> aliases, java.util.List<String> ignoreServices,
            int edgeLimit) {
    }
}
