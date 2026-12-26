package ru.vkr.rca.app.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import ru.vkr.rca.app.config.RcaProperties;

/** Карточки сценариев (docs/4.8, раздел 1): YAML, заполнены до запусков. */
@Component
public class ScenarioCards {

    private final Path dir;

    public ScenarioCards(RcaProperties props) {
        this.dir = Path.of(props.scenariosDir() == null ? "../scenarios" : props.scenariosDir()).toAbsolutePath().normalize();
    }

    public Optional<Map<String, Object>> get(String id) {
        if (id == null || !id.matches("[a-z0-9][a-z0-9-]*")) {
            return Optional.empty();
        }
        Path f = dir.resolve(id + ".yaml");
        if (!Files.exists(f)) {
            return Optional.empty();
        }
        try {
            Map<String, Object> card = new Yaml().load(Files.readString(f));
            return Optional.ofNullable(card);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<String> ids() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".yaml")).sorted()
                    .forEach(n -> out.add(n.substring(0, n.length() - 5)));
        } catch (IOException e) {
            return List.of();
        }
        return out;
    }
}
