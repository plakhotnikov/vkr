package ru.vkr.rca.app.web;

import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.ProtocolStore;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.run.Investigations;

/**
 * Приёмник webhook Alertmanager: группа алертов → инцидент (решение 7). Окна W и B фиксируются
 * в момент приёма. Повторная доставка той же группы ({@code groupKey}), пока она горит, нового
 * инцидента не создаёт.
 */
@RestController
public class AlertWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookController.class);
    private static final DateTimeFormatter ID_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);

    private final ProtocolStore store;
    private final Investigations investigations;
    private final RcaProperties props;
    private final Map<String, String> openGroups = new ConcurrentHashMap<>();
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();
    private final JsonMapper json = JsonMapper.builder().build();

    public AlertWebhookController(ProtocolStore store, Investigations investigations, RcaProperties props) {
        this.store = store;
        this.investigations = investigations;
        this.props = props;
    }

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        return Map.of("ok", true, "open_incidents", openGroups.size(), "auto_investigate", props.autoInvestigate(),
                "auto_strategy", props.autoStrategy());
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/alerts")
    public Map<String, Object> alerts(@RequestBody Map<String, Object> payload) {
        Instant received = Instant.now();
        store.appendWebhookLog(json.writeValueAsString(Map.of("received", received.toString(), "payload", payload)));
        String groupKey = String.valueOf(payload.getOrDefault("groupKey", ""));
        if ("resolved".equals(payload.get("status"))) {
            String id = openGroups.remove(groupKey);
            return Map.of("status", "resolved", "incident", String.valueOf(id));
        }
        if (openGroups.containsKey(groupKey)) {
            return Map.of("status", "duplicate", "incident", openGroups.get(groupKey));
        }
        List<Alert> firing = ((List<Map<String, Object>>) payload.getOrDefault("alerts", List.of())).stream()
                .filter(a -> "firing".equals(a.get("status"))).map(Alert::fromAlertmanager).toList();
        if (firing.isEmpty()) {
            return Map.of("status", "ignored");
        }
        String id = "inc-" + ID_TS.format(received) + "-" + shortHash(groupKey);
        Incident incident = Incident.fromAlerts(id, firing, received, props.before(), props.base());
        openGroups.put(groupKey, id);
        store.saveIncident(incident);
        log.info("incident {}: {}", id, firing.stream().map(a -> a.name() + ":" + a.labels().getOrDefault("service_name", "")).toList());
        if (props.autoInvestigate()) {
            runs.submit(() -> {
                RunProtocol p = investigations.run(incident, props.autoStrategy(), null, null, null);
                log.info("incident {} run {}: stop={} usage={} error={}", id, p.runId, p.stopReason, p.usage, p.error);
            });
        }
        return Map.of("status", "created", "incident", id);
    }

    static String shortHash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes());
            return HexFormat.of().formatHex(d).substring(0, 6);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
