package ru.vkr.rca.telemetry.provider;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import ru.vkr.rca.telemetry.model.Edge;
import ru.vkr.rca.telemetry.model.Provenance;

/** Рёбра u → v из метрик коннектора {@code service_graph} OTel Collector (решение 11). */
@Component
public class ServiceGraphTopologyProvider implements TopologyProvider {

    static final String REQ = "traces_service_graph_request_total";
    static final String FAILED = "traces_service_graph_request_failed_total";

    private final MetricsProvider prom;

    public ServiceGraphTopologyProvider(MetricsProvider prom) {
        this.prom = prom;
    }

    @Override
    public String name() {
        return "service_graph";
    }

    @Override
    public List<Edge> edges(Instant start, Instant end) {
        long seconds = Math.max(60, Duration.between(start, end).toSeconds());
        String by = "client, server, connection_type";
        String qReq = "sum by (%s) (increase(%s[%ds]))".formatted(by, REQ, seconds);
        String qFail = "sum by (%s) (increase(%s[%ds]))".formatted(by, FAILED, seconds);
        Map<String, Double> failed = new HashMap<>();
        for (MetricsProvider.Sample s : prom.queryInstant(qFail, end)) {
            failed.put(key(s.labels()), s.value());
        }
        List<Edge> out = new ArrayList<>();
        for (MetricsProvider.Sample s : prom.queryInstant(qReq, end)) {
            Map<String, String> l = s.labels();
            out.add(new Edge(l.getOrDefault("client", "?"), l.getOrDefault("server", "?"),
                    l.getOrDefault("connection_type", ""), round(s.value()), round(failed.getOrDefault(key(l), 0.0)),
                    new Provenance(name(), qReq, null)));
        }
        out.sort(Comparator.comparing(Edge::client).thenComparing(Edge::server));
        return out;
    }

    private static String key(Map<String, String> l) {
        return l.get("client") + "|" + l.get("server") + "|" + l.getOrDefault("connection_type", "");
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
