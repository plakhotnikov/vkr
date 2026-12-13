package ru.vkr.rca.telemetry.model;

import java.time.Instant;

/** e = (s, t, reason, message, ρ). */
public record K8sEvent(ServiceRef s, Instant t, String type, String reason, String object, String message, Provenance rho) {
}
