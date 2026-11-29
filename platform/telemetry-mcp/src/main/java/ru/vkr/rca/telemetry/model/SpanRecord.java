package ru.vkr.rca.telemetry.model;

import java.time.Instant;
import java.util.Map;

/** sp = (traceId, spanId, parentId, s, operation, t, duration, status, ρ). */
public record SpanRecord(
        String traceId,
        String spanId,
        String parentId,
        ServiceRef s,
        String operation,
        Instant t,
        double durationMs,
        String status,
        Map<String, Object> attributes,
        Provenance rho) {
}
