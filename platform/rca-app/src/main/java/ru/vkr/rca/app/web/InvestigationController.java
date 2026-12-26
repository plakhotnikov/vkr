package ru.vkr.rca.app.web;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.ProtocolStore;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.eval.ScenarioCards;
import ru.vkr.rca.app.mcp.TelemetryMcp;
import ru.vkr.rca.app.run.Investigations;

/**
 * Ручной запуск расследования (решение 7: «сервис + время → один искусственный алерт»),
 * запуск по уже сохранённому инциденту или по активным алертам Alertmanager. Синхронно:
 * ответ — сводка запуска, полный протокол — {@code GET /api/runs/{id}}.
 */
@RestController
public class InvestigationController {

    private static final DateTimeFormatter ID_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);

    private final Investigations investigations;
    private final ScenarioCards cards;
    private final TelemetryMcp mcp;
    private final ProtocolStore store;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();

    public InvestigationController(Investigations investigations, ScenarioCards cards, TelemetryMcp mcp, ProtocolStore store,
            RcaProperties props) {
        this.investigations = investigations;
        this.cards = cards;
        this.mcp = mcp;
        this.store = store;
        this.props = props;
    }

    /**
     * @param service сервис для ручного запуска
     * @param at время начала (ISO), по умолчанию — сейчас
     * @param fromAlertmanager взять активные алерты
     * @param incidentId повторить запуск по сохранённому инциденту (те же окна)
     * @param strategy S1 | S3 | S4 | S5, по умолчанию vkr.rca.auto-strategy
     * @param maxInputTokens C_max
     * @param scenario id карточки: ответ сравнивается с эталоном (тестирование по инциденту)
     */
    public record Request(String service, String at, Boolean fromAlertmanager, String incidentId, String strategy, Integer maxSteps,
            Long maxInputTokens, String scenario) {
    }

    @PostMapping("/api/investigations")
    public Map<String, Object> investigate(@RequestBody Request req) throws Exception {
        Instant now = Instant.now();
        Incident incident;
        if (req.incidentId() != null) {
            String raw = java.nio.file.Files.readString(store.root().resolve("incidents").resolve(req.incidentId() + ".json"));
            incident = json.readValue(raw, Incident.class);
        } else if (Boolean.TRUE.equals(req.fromAlertmanager())) {
            String text = mcp.call("list_alerts", Map.of(), now.minus(Duration.ofHours(1)), now).text();
            List<Map<String, Object>> raw = json.readValue(text, new TypeReference<>() {
            });
            List<Alert> alerts = raw.stream().filter(a -> "firing".equals(a.get("status"))).map(a -> new Alert(
                    String.valueOf(a.get("name")), castMap(a.get("labels")), (String) a.get("severity"),
                    Instant.parse(String.valueOf(a.get("startsAt"))), "firing", castMap(a.get("annotations")))).toList();
            if (alerts.isEmpty()) {
                throw new IllegalStateException("активных алертов нет");
            }
            incident = Incident.fromAlerts("am-" + ID_TS.format(now), alerts, now, props.before(), props.base());
            store.saveIncident(incident);
        } else {
            Instant at = req.at() == null ? now : Instant.parse(req.at());
            Alert manual = new Alert("ManualInvestigation", Map.of("service_name", req.service()), "manual", at, "firing", Map.of());
            incident = Incident.fromAlerts("manual-" + ID_TS.format(now), List.of(manual), now, props.before(), props.base());
            store.saveIncident(incident);
        }
        RunProtocol p = investigations.run(incident, req.strategy(), req.maxInputTokens(), req.maxSteps(), req.scenario());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", p.runId);
        out.put("strategy", p.strategy);
        out.put("incident", incident.id());
        out.put("stop_reason", p.stopReason);
        out.put("usage", p.usage);
        out.put("timing", p.timing);
        out.put("tool_calls", p.calls.size());
        out.put("error", p.error);
        if (p.context != null) {
            out.put("context", Map.of("signals_total", p.context.getOrDefault("signals_total", 0),
                    "signals_packed", p.context.getOrDefault("signals_packed", 0),
                    "suspects", p.context.getOrDefault("suspects", List.of())));
        }
        out.put("answer", p.answer);
        out.put("ref_check", p.refCheck);
        out.put("evaluation", p.evaluation);
        return out;
    }

    /** Инциденты, созданные не раньше {@code since} (ISO): по ним скрипт сценария находит свой инцидент. */
    @GetMapping("/api/incidents")
    public List<Map<String, Object>> incidents(@org.springframework.web.bind.annotation.RequestParam(required = false) String since)
            throws java.io.IOException {
        Instant from = since == null ? Instant.EPOCH : Instant.parse(since);
        java.nio.file.Path dir = store.root().resolve("incidents");
        if (!java.nio.file.Files.isDirectory(dir)) {
            return List.of();
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        try (var files = java.nio.file.Files.list(dir)) {
            for (java.nio.file.Path f : files.filter(x -> x.toString().endsWith(".json")).toList()) {
                Incident inc = json.readValue(java.nio.file.Files.readString(f), Incident.class);
                if (!inc.tRun().isBefore(from)) {
                    out.add(Map.of("id", inc.id(), "t_run", inc.tRun().toString(), "t0", inc.t0().toString(),
                            "alerts", inc.alerts().stream().map(a -> a.name() + ":" + ru.vkr.rca.app.oneshot.OneShotInvestigator
                                    .alertServices(new Incident(inc.id(), List.of(a), inc.t0(), inc.tRun(), inc.window(), inc.baseline())))
                                    .toList()));
                }
            }
        }
        out.sort(java.util.Comparator.comparing(m -> String.valueOf(m.get("t_run"))));
        return out;
    }

    @GetMapping("/api/scenarios")
    public List<String> scenarios() {
        return cards.ids();
    }

    @GetMapping("/api/scenarios/{id}")
    public ResponseEntity<Map<String, Object>> scenario(@PathVariable String id) {
        return cards.get(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @GetMapping(value = "/api/runs/{runId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> run(@PathVariable String runId) {
        return store.readRun(runId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> castMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, String>) m : Map.of();
    }
}
