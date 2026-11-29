package ru.vkr.rca.telemetry.model;

/** s = (cluster, namespace, service); service = null — сервис не определён (docs/4.2, раздел 2). */
public record ServiceRef(String cluster, String namespace, String service) {

    @Override
    public String toString() {
        return service == null ? "<unknown>" : service;
    }
}
