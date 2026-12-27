package ru.vkr.rca.app.run;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.eval.Evaluator;
import ru.vkr.rca.app.eval.ScenarioCards;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.store.InvestigationStore;

/**
 * Запуск стратегии по инциденту: общий протокол, оценка по карточке, сохранение. Сбой стратегии —
 * тоже результат эксперимента: протокол с ошибкой сохраняется.
 */
@Component
public class Investigations {

    private static final Logger log = LoggerFactory.getLogger(Investigations.class);
    private static final DateTimeFormatter RUN_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);

    private final Map<String, DiagnosisStrategy> strategies = new TreeMap<>();
    private final ScenarioCards cards;
    private final InvestigationStore store;
    private final RcaProperties props;

    public Investigations(List<DiagnosisStrategy> all, ScenarioCards cards, InvestigationStore store, RcaProperties props) {
        for (DiagnosisStrategy s : all) {
            for (String id : s.ids()) {
                if (strategies.put(id, s) != null) {
                    throw new IllegalStateException("стратегия " + id + " объявлена дважды");
                }
            }
        }
        this.cards = cards;
        this.store = store;
        this.props = props;
    }

    public java.util.Set<String> strategies() {
        return strategies.keySet();
    }

    /** @param strategy S1…S6; null — {@code vkr.rca.auto-strategy} */
    public RunProtocol run(Incident incident, String strategy, RunOptions options) {
        String id = strategy == null ? props.autoStrategy() : strategy.toUpperCase(Locale.ROOT);
        DiagnosisStrategy s = strategies.get(id);
        if (s == null) {
            throw new IllegalArgumentException("нет стратегии " + id + ", есть: " + strategies.keySet());
        }
        Map<String, Object> card = options.scenario() == null ? null : cards.get(options.scenario())
                .orElseThrow(() -> new IllegalArgumentException("нет карточки " + options.scenario()));

        RunProtocol p = new RunProtocol();
        Instant started = Instant.now();
        p.runId = RUN_TS.format(started) + "-" + id.toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID().toString().substring(0, 6);
        p.incident = incident;
        p.strategy = id;
        p.series = options.series();
        p.conditions = options.conditions();
        p.startedAt = started.toString();
        long t0 = System.nanoTime();
        try {
            s.diagnose(incident, id, options, p);
        } catch (RuntimeException e) {
            p.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (p.stopReason == null) {
                p.stopReason = "error";
            }
            log.warn("run {} failed", p.runId, e);
        }
        // Стратегия может задать время сама (S6: без приведения ответа к H).
        if (p.timing.get("total_seconds") == 0.0) {
            p.timing.put("total_seconds", Math.round((System.nanoTime() - t0) / 1e7) / 100.0);
        }
        if (card != null) {
            p.scenario = options.scenario();
            p.evaluation = Evaluator.evaluate(card, p);
        }
        store.saveRun(p);
        log.info("run {} {}: stop={} in={} requests={} error={}", p.runId, id, p.stopReason, p.inputTokens(),
                p.usage.get("llm_requests"), p.error);
        return p;
    }
}
