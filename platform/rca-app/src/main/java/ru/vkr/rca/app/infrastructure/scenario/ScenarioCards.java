package ru.vkr.rca.app.infrastructure.scenario;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.domain.evaluation.ScenarioCard;

/** Карточки сценариев: файл {@code <id>.yaml} на сценарий. Читаются при каждом обращении — карточку можно править без перезапуска. */
@Component
public class ScenarioCards {

    private static final Logger log = LoggerFactory.getLogger(ScenarioCards.class);
    private static final String EXTENSION = ".yaml";
    private static final String ID_PATTERN = "[a-z0-9][a-z0-9-]*";

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record CardYaml(String id, String split, ScenarioCard.Injection inject, GroundTruthYaml groundTruth, List<String> expectedSymptoms,
            String expectedRules) {

        ScenarioCard toDomain() {
            return new ScenarioCard(id, split, inject, groundTruth == null ? null : groundTruth.toDomain(), expectedSymptoms, expectedRules);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record GroundTruthYaml(String service, List<String> services, String causeGroup, String subtype, List<String> referenceActions) {

        ScenarioCard.GroundTruth toDomain() {
            return new ScenarioCard.GroundTruth(service, services, causeGroup, subtype, referenceActions);
        }
    }

    private final Path directory;
    private final JsonMapper json;

    public ScenarioCards(RcaProperties props, JsonMapper json) {
        this.directory = Path.of(props.scenariosDir()).toAbsolutePath().normalize();
        this.json = json;
        if (!Files.isDirectory(directory)) {
            log.warn("папки карточек нет: {} (vkr.rca.scenarios-dir); оценка по карточке недоступна", directory);
        }
    }

    public Optional<ScenarioCard> find(String id) {
        if (!id.matches(ID_PATTERN)) {
            return Optional.empty();
        }
        Path file = directory.resolve(id + EXTENSION);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            Map<String, Object> yaml = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file));
            return Optional.ofNullable(yaml).map(card -> json.convertValue(card, CardYaml.class).toDomain());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<String> ids() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(f -> f.getFileName().toString()).filter(name -> name.endsWith(EXTENSION))
                    .map(name -> name.substring(0, name.length() - EXTENSION.length())).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
