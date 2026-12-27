package ru.vkr.rca.app.domain.run;

/** Откуда брать граф сервисов. */
public enum TopologySource {
    NONE("none"), SERVICE_GRAPH("service_graph"), STATIC("static");

    private final String code;

    TopologySource(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
