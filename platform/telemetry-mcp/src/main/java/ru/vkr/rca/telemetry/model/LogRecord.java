package ru.vkr.rca.telemetry.model;

import java.time.Instant;

/** l = (s, t, level, message, traceId?, ρ). */
public record LogRecord(ServiceRef s, Instant t, String level, String message, String traceId, Provenance rho) {
}
