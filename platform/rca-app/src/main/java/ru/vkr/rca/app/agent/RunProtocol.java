package ru.vkr.rca.app.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Incident;

/** Протокол запуска: снимок настроек, шаги с гипотезами, вызовы R1..Rn, расход, причина остановки. */
public class RunProtocol {

    public String runId;
    public Incident incident;
    public String strategy;
    public String model;
    public String promptVersion;
    public RcaProperties.Limits limits;
    public String startedAt;
    public List<Map<String, Object>> steps = new ArrayList<>();
    public List<Map<String, Object>> calls = new ArrayList<>();
    public Map<String, Number> usage = new LinkedHashMap<>(Map.of(
            "input_tokens", 0L, "cached_input_tokens", 0L, "output_tokens", 0L, "llm_requests", 0));
    public Map<String, Double> timing = new LinkedHashMap<>(Map.of(
            "llm_seconds", 0.0, "tools_seconds", 0.0, "total_seconds", 0.0));
    public String stopReason;
    public Map<String, Object> answer;
    public List<Map<String, Object>> refCheck;
    public String error;

    void addUsage(long in, long cached, long out) {
        usage.merge("input_tokens", in, (a, b) -> a.longValue() + b.longValue());
        usage.merge("cached_input_tokens", cached, (a, b) -> a.longValue() + b.longValue());
        usage.merge("output_tokens", out, (a, b) -> a.longValue() + b.longValue());
        usage.merge("llm_requests", 1, (a, b) -> a.intValue() + b.intValue());
    }

    void addTime(String key, double seconds) {
        timing.merge(key, seconds, (a, b) -> Math.round((a + b) * 100) / 100.0);
    }

    long inputTokens() {
        return usage.get("input_tokens").longValue();
    }
}
