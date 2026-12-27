package ru.vkr.rca.app.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Настройки приложения. Неверное значение — отказ при старте.
 *
 * @param autoInvestigate запускать расследование сразу по webhook
 * @param autoStrategy стратегия по умолчанию
 * @param before Δ_before — сколько захватить до начала инцидента
 * @param base Δ_base — длина базового окна B
 * @param swaggerUi отдавать Swagger UI на /swagger-ui.html
 */
@Validated
@ConfigurationProperties("vkr.rca")
public record RcaProperties(@NotBlank String scenariosDir, boolean autoInvestigate, @NotBlank String autoStrategy,
        @NotNull @DurationMin(seconds = 1) Duration before, @NotNull @DurationMin(seconds = 1) Duration base, boolean swaggerUi,
        @NotNull @Valid Background background, @NotNull @Valid Llm llm, @NotNull @Valid Limits limits, @NotNull @Valid OneShot oneShot,
        @NotNull @Valid Naive naive, @NotNull @Valid Holmes holmes) {

    /**
     * Автоматические расследования по webhook.
     *
     * @param parallelism сколько идёт одновременно
     * @param queueCapacity сколько ждёт; сверх этого запуск отклоняется с записью в журнал
     * @param shutdownTimeout сколько ждать идущие при остановке приложения
     */
    public record Background(@Min(1) int parallelism, @Min(0) int queueCapacity, @NotNull Duration shutdownTimeout) {
    }

    /**
     * OpenAI-совместимый API: OpenAI напрямую или общий LLM-прокси (LiteLLM), решение 20.
     * {@code temperature} — только если модель позволяет: у gpt-5.4-mini лишь при reasoning_effort=none.
     */
    public record Llm(@NotBlank @Pattern(regexp = "https?://.+") String baseUrl, String apiKey, @NotBlank String model, String reasoningEffort,
            Double temperature, @NotNull @DurationMin(seconds = 1) Duration connectTimeout, @NotNull @DurationMin(seconds = 1) Duration timeout) {

        /** Ключ не должен попасть в журнал через toString(). */
        @Override
        public String toString() {
            return "Llm[baseUrl=" + baseUrl + ", model=" + model + ", reasoningEffort=" + reasoningEffort + ", temperature=" + temperature
                    + ", timeout=" + timeout + "]";
        }
    }

    /** β = (T_max, N_max, C_max) и параметры остановки (docs/4.2 раздел 6, docs/4.4 раздел 5). */
    public record Limits(@Min(1) int maxSteps, @Min(1) long maxInputTokens, @NotNull @DurationMin(seconds = 1) Duration maxTime,
            @Min(0) long reserveTokens, @Min(1) int stallSteps, @Min(1) int maxOutputTokens) {
    }

    /**
     * Однократные стратегии S1, S3, S4 (docs/4.4, разделы 1–3). Настройки отбора подозреваемых
     * подбираются на тренировочных сценариях (docs/4.8, раздел 4).
     *
     * @param dDown глубина вниз по рёбрам от сервисов алертов
     * @param dUp глубина вверх
     * @param gamma странность вызываемого снимает подозрение с вызывающего
     * @param delta надбавка за событие K8s
     * @param maxInputTokens C_max по умолчанию — лимит входных токенов единственного запроса
     * @param aliases виртуальные вершины графа → сервисы K8s (решение 47)
     * @param ignoreServices служебные вершины, не бывают подозреваемыми
     * @param edgeLimit сколько рёбер между кандидатами класть в обязательную часть
     */
    public record OneShot(@Min(0) int dDown, @Min(0) int dUp, @DecimalMin("0") @DecimalMax("1") double gamma, @DecimalMin("0") double delta,
            @Min(1) int topK, @DecimalMin("0") @DecimalMax("1") double noGraphThreshold, @DecimalMin("0") @DecimalMax("1") double k8sStrong,
            @Min(1) long maxInputTokens, @Min(1) int maxOutputTokens, Map<String, String> aliases, List<String> ignoreServices,
            @Min(0) int edgeLimit) {

        public OneShot {
            aliases = aliases == null ? Map.of() : aliases;
            ignoreServices = ignoreServices == null ? List.of() : ignoreServices;
        }
    }

    /**
     * S2 «в лоб»: какие сырые данные кладём в запрос.
     *
     * @param logQuery LogQL без отбора по уровню
     * @param logLines сколько последних строк взять (в запрос войдёт, сколько влезет)
     * @param metricsShare наибольшая доля лимита под метрики, остальное — логи
     */
    public record Naive(@NotBlank String logQuery, @Min(1) int logLines, @NotBlank String step,
            @DecimalMin("0") @DecimalMax("1") double metricsShare, @NotEmpty List<@Valid RawMetric> metrics) {
    }

    /** @param query PromQL с одной меткой — именем сервиса */
    public record RawMetric(@NotBlank String name, @NotBlank String query) {
    }

    /** S6: @param command запуск HolmesGPT (stand/holmes/ask.sh) */
    public record Holmes(@NotBlank String command, @Min(1) int maxSteps, @NotNull @DurationMin(seconds = 1) Duration timeout) {
    }
}
