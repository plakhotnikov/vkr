package ru.vkr.rca.telemetry.signals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.K8sEvent;
import ru.vkr.rca.telemetry.model.LogRecord;
import ru.vkr.rca.telemetry.model.MetricSeries;
import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;
import ru.vkr.rca.telemetry.model.SpanRecord;
import ru.vkr.rca.telemetry.provider.ClusterProvider;
import ru.vkr.rca.telemetry.provider.LogsProvider;
import ru.vkr.rca.telemetry.provider.MetricsProvider;
import ru.vkr.rca.telemetry.provider.TracesProvider;
import ru.vkr.rca.telemetry.tools.SourceGate;

/** П. 4.7: недоступный источник не роняет сбор сигналов и виден в отчёте. */
class DisabledSourcesTest {

    private static final Instant B = Instant.parse("2026-12-26T10:00:00Z"), W = B.plus(Duration.ofHours(1)), E = W.plus(Duration.ofMinutes(20));
    private final List<String> asked = new ArrayList<>();
    private boolean prometheusDown;

    private final MetricsProvider metrics = new MetricsProvider() {
        @Override
        public List<MetricSeries> queryRange(String q, Instant s, Instant e, String step) {
            asked.add(q);
            if (prometheusDown) {
                throw new IllegalStateException("connection refused");
            }
            return List.of();
        }

        @Override
        public List<Sample> queryInstant(String q, Instant at) {
            return List.of();
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    };
    private final LogsProvider logs = new LogsProvider() {
        @Override
        public List<LogRecord> query(String q, Instant s, Instant e, int limit) {
            return List.of();
        }

        @Override
        public List<MetricsProvider.Sample> metric(String q, Instant at) {
            return List.of();
        }

        @Override
        public List<String> services(Instant s, Instant e) {
            return List.of();
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    };
    private final TracesProvider traces = new TracesProvider() {
        @Override
        public List<Map<String, Object>> search(String q, Instant s, Instant e, int limit) {
            return List.of();
        }

        @Override
        public List<SpanRecord> trace(String id) {
            return List.of();
        }

        @Override
        public List<String> services(Instant s, Instant e) {
            return List.of();
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    };
    private final ClusterProvider cluster = new ClusterProvider() {
        @Override
        public List<Map<String, Object>> services() {
            return List.of();
        }

        @Override
        public List<Map<String, Object>> pods() {
            return List.of();
        }

        @Override
        public List<K8sEvent> events(Instant s, Instant e) {
            return List.of(new K8sEvent(new ServiceRef("c", "ns", "cart"), W.plusSeconds(60), "Warning", "OOMKilled", "Pod/cart-1", "oom",
                    new Provenance("k8s", "events", "1")));
        }

        @Override
        public List<K8sEvent> terminations(Instant s, Instant e) {
            return List.of();
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    };

    private SignalExtractor extractor() {
        SignalProperties p = new SignalProperties(3, 3, Duration.ofSeconds(30), "2m", 3, 0.15, "{a=\"b\"}", 100, Duration.ofMinutes(5), 2,
                0.5, "SPAN_KIND_SERVER", 5, 20, 1,
                List.of(new SignalProperties.MetricSpec("cpu", "container_cpu", "container", "cores", "up", 0.1, 0.1),
                        new SignalProperties.MetricSpec("error_ratio", "traces_span_metrics_calls_total", "service_name", "ratio", "up", 0.1, 0.1)),
                Map.of("OOMKilled", 1.0), 0.3, List.of());
        return new SignalExtractor(metrics, logs, traces, cluster, p,
                new TelemetryProperties("c", "ns", "", "", "", "", "ctx", 1000, "none", null));
    }

    @Test
    void realPrometheusFailureIsReported() {
        prometheusDown = true;
        SignalExtractor.Report r = extractor().extract(W, E, B);
        assertThat(r.sources().get("metrics")).containsEntry("ok", false);
        assertThat(r.sources().get("spans")).containsEntry("ok", false);
        assertThat(r.sources().get("logs")).containsEntry("ok", true);
        assertThat(r.signals()).extracting(Signal::service).containsExactly("cart");
    }

    /** Отказ не кэшируется: источник вернулся — следующий запуск видит его. */
    @Test
    void failureIsNotCached() {
        SignalExtractor x = extractor();
        prometheusDown = true;
        x.extract(W, E, B);
        prometheusDown = false;
        assertThat(x.extract(W, E, B).sources().get("metrics")).containsEntry("ok", true);
    }

    @Test
    void withoutTracesSpanMetricsAreNotAsked() {
        SignalExtractor.Report r = extractor().extract(W, E, B, SourceGate.of("traces"));
        assertThat(asked).containsExactly("container_cpu");
        assertThat(r.sources().get("metrics")).containsEntry("ok", true);
        assertThat(r.sources().get("spans")).containsEntry("ok", false);
    }

    @Test
    void allSourcesOff() {
        SignalExtractor.Report r = extractor().extract(W, E, B, SourceGate.of("logs, metrics,traces,k8s"));
        assertThat(r.signals()).isEmpty();
        assertThat(r.sources().values()).allMatch(i -> Boolean.FALSE.equals(i.get("ok")));
    }

    @Test
    void gateChecksPromql() {
        SourceGate g = SourceGate.of("traces");
        g.requireForPromql("container_cpu_usage_seconds_total");
        assertThatThrownBy(() -> g.requireForPromql("traces_service_graph_request_total")).hasMessageContaining("traces");
        assertThatThrownBy(() -> SourceGate.of("disk")).hasMessageContaining("неизвестный источник");
    }
}
