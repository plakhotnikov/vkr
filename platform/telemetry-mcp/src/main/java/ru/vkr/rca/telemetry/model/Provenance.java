package ru.vkr.rca.telemetry.model;

/** ρ = (provider, query, rawId): откуда и каким запросом получена запись. */
public record Provenance(String provider, String query, String rawId) {
}
