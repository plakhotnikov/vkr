package ru.vkr.rca.app.incident;

import java.time.Instant;
import java.util.Map;

/** a = (name, labels, severity, t_start). */
public record Alert(String name, Map<String, String> labels, String severity, Instant startsAt, String status,
        Map<String, String> annotations) {

    @SuppressWarnings("unchecked")
    public static Alert fromAlertmanager(Map<String, Object> a) {
        Map<String, String> labels = (Map<String, String>) a.getOrDefault("labels", Map.of());
        Object status = a.get("status");
        String st = status instanceof Map<?, ?> m ? ("active".equals(m.get("state")) ? "firing" : String.valueOf(m.get("state")))
                : String.valueOf(status == null ? "firing" : status);
        return new Alert(labels.getOrDefault("alertname", "?"), labels, labels.get("severity"),
                Instant.parse(String.valueOf(a.get("startsAt"))), st,
                (Map<String, String>) a.getOrDefault("annotations", Map.of()));
    }
}
