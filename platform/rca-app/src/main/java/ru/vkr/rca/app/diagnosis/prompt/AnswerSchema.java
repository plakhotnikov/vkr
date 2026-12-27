package ru.vkr.rca.app.diagnosis.prompt;

import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.domain.answer.CauseGroup;
import ru.vkr.rca.app.domain.answer.RecommendationKind;

/** Ответ H = (h1, h2, h3, missing), docs/4.2 раздел 5. JSON Schema для strict function calling. */
public final class AnswerSchema {

    /** Имя схемы H в запросе со строгим форматом ответа. */
    public static final String NAME = "rca_answer";

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> REFERENCES = Map.of("type", "array", "items", STRING,
            "description", "Ids of tool calls (R1, R2, ...) or signals (S7) supporting this");

    private static final Map<String, Object> RECOMMENDATION = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("kind", "action", "evidence"),
            "properties", Map.of(
                    "kind", Map.of("type", "string", "enum", RecommendationKind.codes()),
                    "action", STRING,
                    "evidence", REFERENCES));

    private static final Map<String, Object> HYPOTHESIS = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("service", "cause_group", "subtype", "explanation", "evidence", "recommendations"),
            "properties", Map.of(
                    "service", Map.of("type", "string", "description", "Culprit service name as in telemetry (service_name)"),
                    "cause_group", Map.of("type", "string", "enum", CauseGroup.codes()),
                    "subtype", Map.of("type", "string", "description", "Short cause in own words"),
                    "explanation", STRING,
                    "evidence", REFERENCES,
                    "recommendations", Map.of("type", "array", "items", RECOMMENDATION)));

    public static final Map<String, Object> ANSWER = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("hypotheses", "missing"),
            "properties", Map.of(
                    "hypotheses", Map.of("type", "array", "items", HYPOTHESIS, "description", "1 to 3 hypotheses, most likely first"),
                    "missing", Map.of("type", "array", "items", STRING, "description", "What data was lacking")));

    public static final String FINAL_TOOL_NAME = "final_answer";

    public static final Map<String, Object> FINAL_TOOL = Map.of("type", "function", "function", Map.of(
            "name", FINAL_TOOL_NAME,
            "description", "Finish the investigation with the final ranked hypotheses.",
            "parameters", ANSWER,
            "strict", true));

    private AnswerSchema() {
    }
}
