package ru.vkr.rca.app.oneshot;

import java.util.Map;

/**
 * Сигнал ε, как его отдаёт MCP-сервер ({@code get_signals}): сервис, тип, балл 0–1, сводка для LLM,
 * запрос-первоисточник и числа, из которых получен балл.
 */
public record SignalItem(String service, String type, double score, String summary, String source, Map<String, Object> details) {

    /** Причина события K8s (для k8s(v) в формуле ранга). */
    public String reason() {
        Object r = details == null ? null : details.get("reason");
        return r == null ? null : r.toString();
    }
}
