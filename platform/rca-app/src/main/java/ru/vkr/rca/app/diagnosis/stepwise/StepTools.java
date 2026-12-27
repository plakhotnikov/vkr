package ru.vkr.rca.app.diagnosis.stepwise;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.domain.answer.CauseGroup;
import ru.vkr.rca.app.domain.answer.Hypothesis;

/**
 * Гипотезы на каждом шаге (решение 30): к параметрам каждого инструмента добавляются два
 * обязательных поля — текущие гипотезы H_k и что проверяет вызов. Модель заполняет их по схеме
 * вместе с вызовом, платформа забирает их в протокол и до MCP-сервера не передаёт.
 */
final class StepTools {

    private static final String HYPOTHESES = "hypotheses";
    private static final String NEXT_CHECK = "next_check";
    private static final int MAX_HYPOTHESES = 3;

    // Ключи JSON Schema и описания инструмента.
    private static final String FUNCTION = "function";
    private static final String PARAMETERS = "parameters";
    private static final String PROPERTIES = "properties";
    private static final String REQUIRED = "required";

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> HYPOTHESES_SCHEMA = Map.of(
            "type", "array",
            "description", "Your current 1-3 hypotheses, most likely first",
            "items", Map.of("type", "object",
                    REQUIRED, List.of("service", "cause_group", "subtype", "evidence"),
                    PROPERTIES, Map.of(
                            "service", STRING,
                            "cause_group", Map.of("type", "string", "enum", CauseGroup.codes()),
                            "subtype", STRING,
                            "evidence", Map.of("type", "array", "items", STRING))));

    /** Аргументы вызова, разобранные на поля шага и то, что понимает инструмент. */
    record StepArguments(List<Hypothesis> hypotheses, String nextCheck, Map<String, Object> toolArguments) {
    }

    private StepTools() {
    }

    /** Инструменты сервера телеметрии с полями шага. */
    static List<Map<String, Object>> withStepFields(List<Map<String, Object>> tools) {
        return tools.stream().map(StepTools::withStepFields).toList();
    }

    private static Map<String, Object> withStepFields(Map<String, Object> tool) {
        Map<String, Object> function = copyOf(tool.get(FUNCTION));
        Map<String, Object> parameters = copyOf(function.get(PARAMETERS));
        // Поля шага — первыми: сначала вывод из увиденного, затем запрос.
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(HYPOTHESES, HYPOTHESES_SCHEMA);
        properties.put(NEXT_CHECK, Map.of("type", "string", "description", "What this call checks and why"));
        properties.putAll(copyOf(parameters.get(PROPERTIES)));
        List<Object> required = new ArrayList<>(List.of(HYPOTHESES, NEXT_CHECK));
        if (parameters.get(REQUIRED) instanceof List<?> own) {
            required.addAll(own);
        }
        parameters.put(PROPERTIES, properties);
        parameters.put(REQUIRED, required);
        function.put(PARAMETERS, parameters);
        return Map.of("type", FUNCTION, FUNCTION, function);
    }

    /** Отделяет поля шага от аргументов инструмента. */
    static StepArguments split(Map<String, Object> arguments) {
        Map<String, Object> toolArguments = new LinkedHashMap<>(arguments);
        Object hypotheses = toolArguments.remove(HYPOTHESES);
        Object nextCheck = toolArguments.remove(NEXT_CHECK);
        return new StepArguments(hypotheses(hypotheses), text(nextCheck), toolArguments);
    }

    private static List<Hypothesis> hypotheses(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(h -> h instanceof Map<?, ?> m && m.get("service") != null).limit(MAX_HYPOTHESES).map(h -> {
            Map<?, ?> fields = (Map<?, ?>) h;
            return Hypothesis.ofStep(text(fields.get("service")), text(fields.get("cause_group")), text(fields.get("subtype")),
                    fields.get("evidence") instanceof List<?> evidence ? evidence.stream().map(String::valueOf).toList() : List.of());
        }).toList();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Map<String, Object> copyOf(Object jsonObject) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (jsonObject instanceof Map<?, ?> map) {
            map.forEach((key, value) -> copy.put(String.valueOf(key), value));
        }
        return copy;
    }
}
