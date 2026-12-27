package ru.vkr.rca.app.application.error;

import java.util.Locale;

/** Коды отклонённых запросов. */
public enum ErrorCode {
    VALIDATION_FAILED, MALFORMED_REQUEST, INCIDENT_SOURCE_INVALID, UNKNOWN_STRATEGY, UNKNOWN_SCENARIO, UNSUPPORTED_CONDITIONS,
    NO_ACTIVE_ALERTS, NOT_FOUND, REQUEST_FAILED, TELEMETRY_UNAVAILABLE, INTERNAL_ERROR;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
