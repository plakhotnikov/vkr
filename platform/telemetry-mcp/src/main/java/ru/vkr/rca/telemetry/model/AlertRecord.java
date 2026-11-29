package ru.vkr.rca.telemetry.model;

import java.time.Instant;
import java.util.Map;

public record AlertRecord(String name, Map<String, String> labels, String severity, Instant startsAt, String status,
        Map<String, String> annotations) {
}
