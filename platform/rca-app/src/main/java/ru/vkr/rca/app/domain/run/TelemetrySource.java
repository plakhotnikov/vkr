package ru.vkr.rca.app.domain.run;

/** Источник телеметрии, который можно объявить недоступным. */
public enum TelemetrySource {
    K8S("k8s"), LOGS("logs"), METRICS("metrics"), TRACES("traces");

    private final String code;

    TelemetrySource(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
