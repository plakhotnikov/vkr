package ru.vkr.rca.app.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Incident;

/** Хранение инцидентов и протоколов: {@code runs/incidents/<id>.json}, {@code runs/<incident>/<run>.json}. */
@Component
public class ProtocolStore {

    private final Path root;
    private final JsonMapper json = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    public ProtocolStore(RcaProperties props) {
        this.root = Path.of(props.runsDir()).toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    public void saveIncident(Incident incident) {
        write(root.resolve("incidents").resolve(incident.id() + ".json"), incident);
    }

    public Path saveRun(RunProtocol p) {
        Path path = root.resolve(p.incident.id()).resolve(p.runId + ".json");
        write(path, p);
        return path;
    }

    public Optional<String> readRun(String runId) {
        try (Stream<Path> files = Files.walk(root, 2)) {
            return files.filter(f -> f.getFileName().toString().equals(runId + ".json")).findFirst().map(f -> {
                try {
                    return Files.readString(f);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public void appendWebhookLog(String line) {
        try {
            Path p = root.resolve("incidents").resolve("webhook.log.jsonl");
            Files.createDirectories(p.getParent());
            Files.writeString(p, line + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void write(Path path, Object value) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, json.writeValueAsString(value));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
