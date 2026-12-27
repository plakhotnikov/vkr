package ru.vkr.rca.app.diagnosis.prompt;

import java.util.List;
import java.util.Map;

/** Сообщения Chat Completions. */
public final class ChatMessages {

    private static final String ROLE = "role";
    private static final String CONTENT = "content";

    private ChatMessages() {
    }

    public static Map<String, Object> system(String content) {
        return Map.of(ROLE, "system", CONTENT, content);
    }

    public static Map<String, Object> user(String content) {
        return Map.of(ROLE, "user", CONTENT, content);
    }

    /** Результат инструмента. @param requestId номер вызова, который дала модель */
    public static Map<String, Object> toolResult(String requestId, String content) {
        return Map.of(ROLE, "tool", "tool_call_id", requestId, CONTENT, content);
    }

    /** Запрос без истории: инструкция и данные. */
    public static List<Map<String, Object>> singleRequest(String systemPrompt, String user) {
        return List.of(system(systemPrompt), user(user));
    }
}
