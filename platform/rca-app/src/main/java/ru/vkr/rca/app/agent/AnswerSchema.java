package ru.vkr.rca.app.agent;

import java.util.List;
import java.util.Map;

/** Ответ H = (h1, h2, h3, missing), docs/4.2 раздел 5. JSON Schema для strict function calling. */
public final class AnswerSchema {

    /** ~8 групп причин (решение 17). */
    public static final List<String> CAUSE_GROUPS = List.of(
            "resource_exhaustion", // закончились ресурсы (CPU, память, OOM)
            "dependency_failure", // зависимость недоступна или отвечает ошибками
            "code_error", // ошибка в коде сервиса
            "latency", // рост задержки (сеть, медленная зависимость)
            "messaging", // проблема с очередью сообщений
            "bad_deploy_or_config", // неудачный деплой или изменение конфигурации
            "traffic_overload", // перегрузка трафиком
            "other");

    private static final Map<String, Object> STR = Map.of("type", "string");
    private static final Map<String, Object> REFS = Map.of("type", "array", "items", STR,
            "description", "Ids of tool calls (R1, R2, ...) or signals (S7) supporting this");

    private static final Map<String, Object> RECOMMENDATION = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("kind", "action", "evidence"),
            "properties", Map.of(
                    "kind", Map.of("type", "string", "enum", List.of("check", "fix")),
                    "action", STR,
                    "evidence", REFS));

    private static final Map<String, Object> HYPOTHESIS = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("service", "cause_group", "subtype", "explanation", "evidence", "recommendations"),
            "properties", Map.of(
                    "service", Map.of("type", "string", "description", "Culprit service name as in telemetry (service_name)"),
                    "cause_group", Map.of("type", "string", "enum", CAUSE_GROUPS),
                    "subtype", Map.of("type", "string", "description", "Short cause in own words"),
                    "explanation", STR,
                    "evidence", REFS,
                    "recommendations", Map.of("type", "array", "items", RECOMMENDATION)));

    public static final Map<String, Object> ANSWER = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("hypotheses", "missing"),
            "properties", Map.of(
                    "hypotheses", Map.of("type", "array", "items", HYPOTHESIS, "description", "1 to 3 hypotheses, most likely first"),
                    "missing", Map.of("type", "array", "items", STR, "description", "What data was lacking")));

    public static final String FINAL_TOOL_NAME = "final_answer";

    public static final Map<String, Object> FINAL_TOOL = Map.of("type", "function", "function", Map.of(
            "name", FINAL_TOOL_NAME,
            "description", "Finish the investigation with the final ranked hypotheses.",
            "parameters", ANSWER,
            "strict", true));

    private AnswerSchema() {
    }
}
