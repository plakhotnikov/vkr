package ru.vkr.rca.telemetry.provider;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.Edge;
import ru.vkr.rca.telemetry.model.Provenance;

/**
 * Граф сервисов, описанный вручную в YAML (docs/4.2, раздел 3): когда трассировок нет.
 * Файл читается при каждом запросе — правка графа не требует перезапуска. Времени у такого графа
 * нет: рёбра одинаковы для любого окна, числа вызовов и ошибок неизвестны ({@code declared}).
 *
 * <pre>
 * edges:
 *   checkout: [payment, shipping]            # client: [server, …]
 * async:
 *   accounting: [kafka]
 * </pre>
 */
@Component
public class StaticTopologyProvider implements TopologyProvider {

    private final TelemetryProperties props;

    public StaticTopologyProvider(TelemetryProperties props) {
        this.props = props;
    }

    @Override
    public String name() {
        return "static";
    }

    @Override
    public List<Edge> edges(Instant start, Instant end) {
        if (props.topologyFile() == null || props.topologyFile().isBlank()) {
            throw new IllegalStateException("не задан vkr.telemetry.topology-file");
        }
        Path file = Path.of(props.topologyFile()).toAbsolutePath().normalize();
        try {
            return parse(Files.readString(file), file.getFileName().toString());
        } catch (IOException e) {
            throw new UncheckedIOException("файл графа: " + file, e);
        }
    }

    static List<Edge> parse(String yaml, String source) {
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        if (!(root instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException(source + ": ожидается объект с ключом edges");
        }
        List<Edge> out = new ArrayList<>();
        read(m.get("edges"), "", source, out);
        read(m.get("async"), "messaging_system", source, out);
        if (out.isEmpty()) {
            throw new IllegalArgumentException(source + ": нет ни одного ребра");
        }
        return out;
    }

    private static void read(Object section, String type, String source, List<Edge> out) {
        if (section == null) {
            return;
        }
        if (!(section instanceof Map<?, ?> clients)) {
            throw new IllegalArgumentException(source + ": ожидается «client: [server, …]»");
        }
        clients.forEach((client, servers) -> {
            if (!(servers instanceof List<?> l)) {
                throw new IllegalArgumentException(source + ": у " + client + " ожидается список сервисов");
            }
            l.forEach(s -> out.add(new Edge(String.valueOf(client), String.valueOf(s), type, 0, 0, true,
                    new Provenance("static", source, client + " -> " + s))));
        });
    }
}
