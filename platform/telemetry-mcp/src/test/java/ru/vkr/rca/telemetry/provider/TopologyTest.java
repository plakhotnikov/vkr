package ru.vkr.rca.telemetry.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.Edge;

class TopologyTest {

    private static final Instant T = Instant.parse("2026-12-26T12:00:00Z");

    private static TelemetryProperties props(String topology, String file) {
        return new TelemetryProperties("c", "ns", "", "", "", "", "ctx", 1000, topology, file);
    }

    @Test
    void readsDeclaredEdges(@TempDir Path dir) throws Exception {
        Path f = Files.writeString(dir.resolve("g.yaml"), "edges:\n  checkout: [payment, shipping]\nasync:\n  accounting: [kafka]\n");
        List<Edge> edges = new StaticTopologyProvider(props("static", f.toString())).edges(T, T);
        assertThat(edges).extracting(e -> e.client() + ">" + e.server() + ":" + e.connectionType())
                .containsExactly("checkout>payment:", "checkout>shipping:", "accounting>kafka:messaging_system");
        assertThat(edges).allMatch(Edge::declared);
    }

    @Test
    void rejectsBrokenFile() {
        assertThatThrownBy(() -> StaticTopologyProvider.parse("edges: {a: b}", "g.yaml")).hasMessageContaining("ожидается список");
        assertThatThrownBy(() -> StaticTopologyProvider.parse("{}", "g.yaml")).hasMessageContaining("нет ни одного ребра");
    }

    @Test
    void demoGraphFileIsValid() {
        assertThat(new StaticTopologyProvider(props("static", "../topology/otel-demo.yaml")).edges(T, T))
                .anyMatch(e -> e.client().equals("product-catalog") && e.server().equals("astronomy-db"));
    }

    /** Новый источник — новый компонент: выбирается по имени без правки остального кода. */
    @Test
    void picksProviderByName() {
        TopologyProvider custom = new TopologyProvider() {
            @Override
            public String name() {
                return "custom";
            }

            @Override
            public List<Edge> edges(Instant s, Instant e) {
                return List.of(new Edge("a", "b", "", 1, 0, null));
            }
        };
        Topologies t = new Topologies(List.of(custom), props("custom", null));
        assertThat(t.edges(null, T, T)).hasSize(1);
        assertThat(t.edges("none", T, T)).isEmpty();
        assertThatThrownBy(() -> t.edges("other", T, T)).hasMessageContaining("нет источника топологии");
    }
}
