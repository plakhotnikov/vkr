package ru.vkr.rca.app.web;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.eval.ScenarioCards;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.mcp.TelemetryMcp;
import ru.vkr.rca.app.oneshot.ContextBuilder;
import ru.vkr.rca.app.run.Investigations;
import ru.vkr.rca.app.run.RunConditions;
import ru.vkr.rca.app.run.RunOptions;
import ru.vkr.rca.app.store.InvestigationStore;

/**
 * REST API расследований: запуск (по инциденту, по активным алертам или вручную «сервис + время»,
 * решение 7), инциденты, протоколы, сводка по запускам, оценка инженера. Запуск синхронный.
 */
@RestController
public class InvestigationController {

    private static final DateTimeFormatter ID_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS").withZone(ZoneOffset.UTC);

    private final Investigations investigations;
    private final ScenarioCards cards;
    private final TelemetryMcp mcp;
    private final InvestigationStore store;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public InvestigationController(Investigations investigations, ScenarioCards cards, TelemetryMcp mcp, InvestigationStore store,
            RcaProperties props) {
        this.investigations = investigations;
        this.cards = cards;
        this.mcp = mcp;
        this.store = store;
        this.props = props;
    }

    public static class NotFound extends RuntimeException {
        public NotFound(String what) {
            super(what);
        }
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Object>> notFound(NotFound e) {
        return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    /**
     * @param service сервис для ручного запуска
     * @param at время начала (ISO), по умолчанию — сейчас
     * @param fromAlertmanager взять активные алерты
     * @param incidentId запуск по сохранённому инциденту (те же окна)
     * @param strategy S1…S6, по умолчанию vkr.rca.auto-strategy
     * @param maxSteps S5, S6
     * @param maxInputTokens C_max
     * @param scenario id карточки: ответ сравнивается с эталоном (тестирование по инциденту)
     * @param disabledSources условие запуска: какие источники считать недоступными — logs, metrics, traces, k8s
     * @param topology условие запуска: источник графа — service_graph, static, none
     * @param series метка серии экспериментов
     */
    public record Request(String service, String at, Boolean fromAlertmanager, String incidentId, String strategy, Integer maxSteps,
            Long maxInputTokens, String scenario, List<String> disabledSources, String topology, String series) {
    }

    @PostMapping("/api/investigations")
    public Map<String, Object> investigate(@RequestBody Request req) {
        Incident incident = incident(req);
        RunProtocol p = investigations.run(incident, req.strategy(), new RunOptions(req.maxInputTokens(), req.maxSteps(), req.scenario(),
                req.series(), new RunConditions(req.disabledSources(), req.topology())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", p.runId);
        out.put("strategy", p.strategy);
        out.put("incident", incident.id());
        out.put("conditions", p.conditions);
        out.put("stop_reason", p.stopReason);
        out.put("usage", p.usage);
        out.put("timing", p.timing);
        out.put("tool_calls", p.calls.size());
        out.put("error", p.error);
        if (p.context != null) {
            out.put("context", Map.of("signals_total", p.context.getOrDefault("signals_total", 0),
                    "signals_packed", p.context.getOrDefault("signals_packed", 0),
                    "sources", p.context.getOrDefault("sources", Map.of()),
                    "suspects", p.context.getOrDefault("suspects", List.of())));
        }
        out.put("answer", p.answer);
        out.put("ref_check", p.refCheck);
        out.put("evaluation", p.evaluation);
        return out;
    }

    private Incident incident(Request req) {
        Instant now = Instant.now();
        if (req.incidentId() != null) {
            return store.incident(req.incidentId()).orElseThrow(() -> new NotFound("нет инцидента " + req.incidentId()));
        }
        List<Alert> alerts;
        if (Boolean.TRUE.equals(req.fromAlertmanager())) {
            List<Map<String, Object>> raw = json.readValue(mcp.call("list_alerts", Map.of()).text(), new TypeReference<>() {
            });
            alerts = raw.stream().filter(a -> "firing".equals(a.get("status"))).map(a -> new Alert(
                    String.valueOf(a.get("name")), castMap(a.get("labels")), (String) a.get("severity"),
                    Instant.parse(String.valueOf(a.get("startsAt"))), "firing", castMap(a.get("annotations")))).toList();
            if (alerts.isEmpty()) {
                throw new IllegalArgumentException("активных алертов нет");
            }
        } else if (req.service() != null) {
            Instant at = req.at() == null ? now : Instant.parse(req.at());
            alerts = List.of(new Alert("ManualInvestigation", Map.of("service_name", req.service()), "manual", at, "firing", Map.of()));
        } else {
            throw new IllegalArgumentException("нужно одно из: incidentId, fromAlertmanager, service");
        }
        Incident incident = Incident.fromAlerts("manual-" + ID_TS.format(now), alerts, now, props.before(), props.base());
        store.saveIncident(incident);
        return incident;
    }

    /** Инциденты, созданные не раньше {@code since} (ISO): по ним скрипт сценария находит свой инцидент. */
    @GetMapping("/api/incidents")
    public List<Map<String, Object>> incidents(@RequestParam(required = false) String since) {
        return store.incidentsSince(since == null ? Instant.EPOCH : Instant.parse(since)).stream()
                .map(inc -> Map.<String, Object>of("id", inc.id(), "t_run", inc.tRun().toString(), "t0", inc.t0().toString(),
                        "alerts", inc.alerts().stream().map(InvestigationController::label).toList()))
                .toList();
    }

    private static String label(Alert a) {
        return a.name() + ":" + ContextBuilder.alertService(a).orElse("?");
    }

    @GetMapping("/api/incidents/{id}")
    public Map<String, Object> incident(@PathVariable String id) {
        Incident inc = store.incident(id).orElseThrow(() -> new NotFound("нет инцидента " + id));
        return Map.of("incident", inc, "late_alerts", store.lateAlerts(id), "runs", store.runs(id, null, null, null));
    }

    /** Сводка по запускам: строка на запуск. По ней stand/summarize.py строит таблицы. */
    @GetMapping("/api/runs")
    public List<Map<String, Object>> runs(@RequestParam(required = false) String incident, @RequestParam(required = false) String scenario,
            @RequestParam(required = false) String strategy, @RequestParam(required = false) String series) {
        return store.runs(incident, scenario, strategy, series);
    }

    @GetMapping("/api/runs/{runId}")
    public RunProtocol run(@PathVariable String runId) {
        return store.run(runId).orElseThrow(() -> new NotFound("нет запуска " + runId));
    }

    @GetMapping("/api/runs/{runId}/reviews")
    public List<Map<String, Object>> reviews(@PathVariable String runId) {
        return store.reviews(runId);
    }

    /** Оценка инженером гипотезы итогового ответа; повторная оценка того же инженера заменяет прежнюю. */
    @PutMapping("/api/hypotheses/{id}/review")
    public Map<String, Object> review(@PathVariable long id, @RequestBody InvestigationStore.Review review) {
        if (review.engineer() == null || review.engineer().isBlank()) {
            throw new IllegalArgumentException("не указан engineer");
        }
        Integer score = review.recommendationScore();
        if (score != null && (score < 0 || score > 2)) {
            throw new IllegalArgumentException("recommendationScore: 0, 1 или 2");
        }
        if (!store.saveReview(id, review)) {
            throw new NotFound("нет итоговой гипотезы " + id);
        }
        return Map.of("ok", true);
    }

    @GetMapping("/api/scenarios")
    public List<String> scenarios() {
        return cards.ids();
    }

    @GetMapping("/api/scenarios/{id}")
    public Map<String, Object> scenario(@PathVariable String id) {
        return cards.get(id).orElseThrow(() -> new NotFound("нет карточки " + id));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> castMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, String>) m : Map.of();
    }
}
