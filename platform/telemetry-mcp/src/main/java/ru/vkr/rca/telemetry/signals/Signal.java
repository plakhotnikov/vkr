package ru.vkr.rca.telemetry.signals;

import java.util.Map;

import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;

/**
 * Сигнал ε = (s, type, summary, score, ρ) — docs/4.2, раздел 4. Короткое сообщение «вот что странно»:
 * сводку читает LLM, балл 0–1 сравним между типами (решение 42), ρ — откуда и каким запросом получен.
 *
 * @param type metric | log | span | k8s
 * @param details числа, из которых получен балл (для протокола и подбора настроек, LLM их не видит)
 */
public record Signal(ServiceRef s, String type, String summary, double score, Provenance rho, Map<String, Object> details) {

    public String service() {
        return s.service();
    }
}
