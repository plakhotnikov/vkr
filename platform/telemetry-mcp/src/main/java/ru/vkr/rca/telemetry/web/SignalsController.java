package ru.vkr.rca.telemetry.web;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.telemetry.signals.Signal;
import ru.vkr.rca.telemetry.signals.SignalExtractor;

/**
 * Сигналы по HTTP — для подбора настроек фильтрации без LLM (docs/4.8, раздел 4) и отладки.
 * Платформа ходит за сигналами через MCP ({@code get_signals}).
 */
@RestController
public class SignalsController {

    private final SignalExtractor extractor;

    public SignalsController(SignalExtractor extractor) {
        this.extractor = extractor;
    }

    /**
     * @param end конец окна W (ISO), по умолчанию — сейчас
     * @param minutes длина W
     * @param baseMinutes длина B
     */
    @GetMapping("/api/signals")
    public Map<String, Object> signals(@RequestParam(required = false) String end, @RequestParam(defaultValue = "20") int minutes,
            @RequestParam(defaultValue = "60") int baseMinutes) {
        Instant e = end == null ? Instant.now() : Instant.parse(end);
        Instant ws = e.minus(Duration.ofMinutes(minutes));
        SignalExtractor.Report r = extractor.extract(ws, e, ws.minus(Duration.ofMinutes(baseMinutes)));
        Map<String, Double> byService = new TreeMap<>();
        for (Signal s : r.signals()) {
            byService.merge(s.service(), s.score(), Math::max);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("window", r.windowStart() + " .. " + r.windowEnd());
        out.put("baseline", r.baselineStart() + " .. " + r.baselineEnd());
        out.put("seconds", r.seconds());
        out.put("sources", r.sources());
        out.put("anomaly_by_service", byService);
        out.put("signals", r.signals().stream()
                .map(s -> String.format(java.util.Locale.ROOT, "%.2f %-16s %-6s %s", s.score(), s.service(), s.type(), s.summary()))
                .toList());
        return out;
    }
}
