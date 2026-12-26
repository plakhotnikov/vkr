package ru.vkr.rca.app.llm;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;

/**
 * Клиент OpenAI-совместимого Chat Completions API. Свой тонкий клиент, а не ChatModel Spring AI:
 * стратегии нужен полный контроль шага — {@code tool_choice}, {@code usage} каждого запроса
 * (решения 18–19), без автоматического выполнения инструментов. Тот же API даёт LLM-прокси (LiteLLM).
 */
@Component
public class LlmClient {

    private final RestClient http;
    private final RcaProperties.Llm cfg;
    private final JsonMapper json = JsonMapper.builder().build();

    public LlmClient(RcaProperties props) {
        this.cfg = props.llm();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(client);
        rf.setReadTimeout(cfg.timeout() == null ? Duration.ofMinutes(3) : cfg.timeout());
        this.http = RestClient.builder()
                .baseUrl(cfg.baseUrl())
                .requestFactory(rf)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + cfg.apiKey())
                .build();
    }

    public String model() {
        return cfg.model();
    }

    /** Ответ одного запроса: сообщение ассистента и фактический расход токенов из {@code usage}. */
    public record Reply(Map<String, Object> message, String content, List<ToolCall> toolCalls, long inputTokens,
            long cachedInputTokens, long outputTokens, String finishReason, double seconds) {
    }

    public record ToolCall(String id, String name, String arguments) {
    }

    /**
     * @param toolChoice "auto" или имя функции, вызов которой обязателен
     * @param runTag метка запуска в поле {@code user}: по ней LLM-прокси разносит затраты по запускам
     */
    public Reply chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools, String toolChoice, int maxOutputTokens,
            String runTag) {
        return chat(messages, tools, toolChoice, null, maxOutputTokens, runTag);
    }

    /**
     * Ответ строго по JSON-схеме (structured output, {@code response_format: json_schema}) — для
     * однократных стратегий: инструментов нет, ответ — сам JSON (docs/4.4, раздел 3).
     */
    public Reply structured(List<Map<String, Object>> messages, String schemaName, Map<String, Object> schema, int maxOutputTokens,
            String runTag) {
        Map<String, Object> rf = Map.of("type", "json_schema",
                "json_schema", Map.of("name", schemaName, "schema", schema, "strict", true));
        return chat(messages, List.of(), null, rf, maxOutputTokens, runTag);
    }

    private Reply chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools, String toolChoice,
            Map<String, Object> responseFormat, int maxOutputTokens, String runTag) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.model());
        if (runTag != null) {
            body.put("user", runTag);
        }
        body.put("messages", messages);
        if (!tools.isEmpty()) {
            body.put("tools", tools);
            body.put("parallel_tool_calls", false);
            body.put("tool_choice", "auto".equals(toolChoice) ? "auto"
                    : Map.of("type", "function", "function", Map.of("name", toolChoice)));
        }
        if (responseFormat != null) {
            body.put("response_format", responseFormat);
        }
        body.put("max_completion_tokens", maxOutputTokens);
        if (cfg.reasoningEffort() != null && !cfg.reasoningEffort().isBlank()) {
            body.put("reasoning_effort", cfg.reasoningEffort());
        }
        if (cfg.temperature() != null) {
            body.put("temperature", cfg.temperature());
        }
        long t0 = System.nanoTime();
        String payload = json.writeValueAsString(body);
        JsonNode resp;
        try {
            resp = post(payload);
        } catch (org.springframework.web.client.ResourceAccessException e) {
            // Сетевой сбой (оборванное TLS-рукопожатие) — один повтор. Ответ API с ошибкой не повторяем.
            t0 = System.nanoTime();
            resp = post(payload);
        }
        double seconds = (System.nanoTime() - t0) / 1e9;
        JsonNode choice = resp.path("choices").get(0);
        JsonNode msg = choice.path("message");
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode tc : msg.path("tool_calls")) {
            calls.add(new ToolCall(tc.path("id").asString(), tc.path("function").path("name").asString(),
                    tc.path("function").path("arguments").asString()));
        }
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        String content = msg.path("content").isNull() ? "" : msg.path("content").asString("");
        assistant.put("content", content);
        if (!calls.isEmpty()) {
            assistant.put("tool_calls", calls.stream().map(c -> Map.of("id", c.id(), "type", "function",
                    "function", Map.of("name", c.name(), "arguments", c.arguments()))).toList());
        }
        JsonNode u = resp.path("usage");
        return new Reply(assistant, content, calls, u.path("prompt_tokens").asLong(),
                u.path("prompt_tokens_details").path("cached_tokens").asLong(0), u.path("completion_tokens").asLong(),
                choice.path("finish_reason").asString(""), seconds);
    }

    private JsonNode post(String payload) {
        return http.post().uri("/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .onStatus(s -> s.isError(), (req, res) -> {
                    throw new LlmException(res.getStatusCode().value() + ": " + new String(res.getBody().readAllBytes()));
                })
                .body(JsonNode.class);
    }

    public static class LlmException extends RuntimeException {
        public LlmException(String message) {
            super(message);
        }
    }
}
