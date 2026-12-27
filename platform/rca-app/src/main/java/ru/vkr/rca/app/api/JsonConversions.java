package ru.vkr.rca.app.api;

import java.time.Duration;
import java.util.Map;

import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.domain.run.RunContext;

/** Преобразования, общие для мапперов API. */
@Component
class JsonConversions {

    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };

    private final JsonMapper json;

    JsonConversions(JsonMapper json) {
        this.json = json;
    }

    /** Снимок контекста у каждой стратегии свой, поэтому в API он — произвольный объект. */
    Map<String, Object> contextFields(RunContext context) {
        return context == null ? null : json.convertValue(context, JSON_OBJECT);
    }

    Map<String, Object> toJsonObject(Object value) {
        return json.convertValue(value, JSON_OBJECT);
    }

    /** Длительность в ISO 8601. */
    static String isoDuration(Duration duration) {
        return duration == null ? null : duration.toString();
    }
}
