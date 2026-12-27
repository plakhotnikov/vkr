package ru.vkr.rca.app.domain.ranking;

/** Сигнал ε: сервис, тип, балл 0–1 и сводка для LLM. */
public record Signal(String service, String type, double score, String summary) {

    /** Тип сигнала из событий Kubernetes: участвует в надбавке δ·k8s(v). */
    static final String K8S = "k8s";
}
