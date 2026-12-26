package ru.vkr.rca.app.web;

import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.run.Investigations;
import ru.vkr.rca.app.run.RunOptions;
import ru.vkr.rca.app.store.InvestigationStore;

/**
 * Приёмник webhook Alertmanager: группа алертов → инцидент (решение 7). Группа — весь namespace
 * (решение 71), поэтому одна поломка с несколькими алертами даёт один инцидент; две одновременные
 * поломки тоже склеятся в один — это ограничение. Окна W и B фиксируются в момент приёма.
 */
@RestController
public class AlertWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookController.class);
    private static final DateTimeFormatter ID_TS = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);

    private final InvestigationStore store;
    private final Investigations investigations;
    private final RcaProperties props;
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();

    public AlertWebhookController(InvestigationStore store, Investigations investigations, RcaProperties props) {
        this.store = store;
        this.investigations = investigations;
        this.props = props;
    }

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        return Map.of("ok", true, "open_incidents", store.openIncidents(), "auto_investigate", props.autoInvestigate(),
                "auto_strategy", props.autoStrategy(), "strategies", investigations.strategies());
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/alerts")
    public Map<String, Object> alerts(@RequestBody Map<String, Object> payload) {
        Instant received = Instant.now();
        String groupKey = String.valueOf(payload.getOrDefault("groupKey", ""));
        List<Alert> all = ((List<Map<String, Object>>) payload.getOrDefault("alerts", List.of())).stream()
                .map(Alert::fromAlertmanager).toList();
        InvestigationStore.GroupUpdate u = store.groupNotification(groupKey, "resolved".equals(payload.get("status")), all, received,
                firing -> Incident.fromAlerts("inc-" + ID_TS.format(received) + "-" + shortHash(groupKey), firing, received, props.before(),
                        props.base()));
        store.logWebhook(received, groupKey, u.status(), u.incidentId(), payload);
        log.info("webhook {}: {} alerts={} late={}", u.status(), u.incidentId(),
                all.stream().map(a -> a.name() + ":" + a.labels().getOrDefault("service_name", "")).toList(), u.lateAlerts());
        if ("created".equals(u.status()) && props.autoInvestigate()) {
            Incident incident = store.incident(u.incidentId()).orElseThrow();
            runs.submit(() -> investigations.run(incident, props.autoStrategy(), RunOptions.DEFAULT));
        }
        return Map.of("status", u.status(), "incident", String.valueOf(u.incidentId()), "late_alerts", u.lateAlerts());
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
