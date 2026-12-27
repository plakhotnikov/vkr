package ru.vkr.rca.telemetry.signals;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки фильтрации (docs/4.2 раздел 4, docs/4.8 раздел 4). Подбираются без LLM на тренировочных
 * сценариях и замораживаются; снимок уходит в протокол каждого запуска.
 *
 * @param theta θ — порог метрики в «нормальных разбросах»; при |z| = θ балл 0.5
 * @param k k — во сколько раз (log2) рост частоты логов / задержки спанов даёт балл 1
 * @param step шаг рядов Prometheus
 * @param rateWindow окно rate() в шаблонах ($rate): не меньше двух интервалов поступления точек
 * @param minPts минимальная длина «хвоста» окна W в точках (решение 59)
 * @param minScore сигналы с меньшим баллом не создаём
 * @param logSelector LogQL-селектор строк уровня WARN и выше
 * @param logSampleLimit сколько строк брать из Loki на кусок окна (выборка, частоты масштабируются)
 * @param logChunk длина куска окна при выборке строк
 * @param logMinCount «новый шаблон» засчитывается от стольких строк в W
 * @param drainSimilarity порог похожести строки на шаблон
 * @param spanKinds виды спанов, по которым считаем операции сервиса
 * @param spanMinCalls минимум вызовов операции в хвосте W
 * @param latencySmoothingMs сглаживание отношения p95 спанов: (W + c) / (B + c)
 * @param traceExamples для скольких лучших сигналов спанов искать примеры trace ID в Tempo
 * @param metrics набор метрик (шаблоны PromQL), одинаков для всех стратегий серии (решение 9)
 * @param k8sWeights балл события K8s по причине (reason)
 * @param k8sDefaultWeight балл прочих событий
 * @param ignoreServices служебные вершины и сервисы, которые не бывают виновниками (решение 47)
 */
@ConfigurationProperties("vkr.signals")
public record SignalProperties(
        double theta,
        double k,
        Duration step,
        String rateWindow,
        int minPts,
        double minScore,
        String logSelector,
        int logSampleLimit,
        Duration logChunk,
        int logMinCount,
        double drainSimilarity,
        String spanKinds,
        int spanMinCalls,
        double latencySmoothingMs,
        int traceExamples,
        List<MetricSpec> metrics,
        Map<String, Double> k8sWeights,
        double k8sDefaultWeight,
        List<String> ignoreServices) {

    /**
     * Метрика набора.
     *
     * @param query PromQL с агрегацией по метке сервиса; {@code $kinds} заменяется на spanKinds
     * @param serviceLabel метка с именем сервиса
     * @param direction up | down | both — какое отклонение странно
     * @param relFloor нижняя граница разброса нормы относительно её уровня
     * @param absFloor нижняя граница разброса в единицах метрики (ε)
     */
    public record MetricSpec(String name, String query, String serviceLabel, String unit, String direction, double relFloor,
            double absFloor) {
    }

    public double k8sWeight(String reason) {
        if (reason == null || k8sWeights == null) {
            return k8sDefaultWeight;
        }
        return k8sWeights.getOrDefault(reason, k8sDefaultWeight);
    }
}
