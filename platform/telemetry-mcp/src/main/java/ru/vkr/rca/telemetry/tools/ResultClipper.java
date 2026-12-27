package ru.vkr.rca.telemetry.tools;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.telemetry.config.TelemetryProperties;

/** Огромный результат обрезается с пометкой «уточни запрос» (docs/4.4, раздел 5). */
@Component
public class ResultClipper {

    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final int limit;

    public ResultClipper(TelemetryProperties props) {
        this.limit = props.maxResultChars() > 0 ? props.maxResultChars() : 6000;
    }

    public String json(Object payload) {
        return json.writeValueAsString(payload);
    }

    public String clip(Object payload) {
        return clip(json.writeValueAsString(payload), limit);
    }

    static String clip(String text, int limit) {
        if (text.length() <= limit) {
            return text;
        }
        return text.substring(0, limit) + "…[TRUNCATED: " + text.length()
                + " chars. Narrow the query: add filters, aggregate, or lower the limit]";
    }
}
