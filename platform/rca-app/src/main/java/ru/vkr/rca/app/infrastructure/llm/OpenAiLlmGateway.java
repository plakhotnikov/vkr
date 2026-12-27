package ru.vkr.rca.app.infrastructure.llm;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.TokenUsage;

/**
 * Клиент OpenAI-совместимого Chat Completions API. Свой тонкий клиент, а не ChatModel Spring AI:
 * стратегии нужен полный контроль шага — {@code tool_choice}, {@code usage} каждого запроса
 * (решения 18–19), без автоматического выполнения инструментов. Тот же API даёт LLM-прокси (LiteLLM).
 */
@Component
class OpenAiLlmGateway implements LlmGateway {

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmGateway.class);
    private static final String FUNCTION = "function";

    private final RestClient http;
    private final RcaProperties.Llm settings;
    private final JsonMapper json;

    OpenAiLlmGateway(RcaProperties props, JsonMapper json) {
        this.settings = props.llm();
        this.json = json;
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(settings.connectTimeout()).build());
        requests.setReadTimeout(settings.timeout());
        this.http = RestClient.builder().baseUrl(settings.baseUrl()).requestFactory(requests)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + settings.apiKey()).build();
        if (settings.apiKey() == null || settings.apiKey().isBlank()) {
            log.warn("ключ LLM не задан (VKR_LLM_API_KEY или OPENAI_API_KEY): работает только S1");
        }
    }

    @Override
    public String model() {
        return settings.model();
    }

    @Override
    public Reply chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools, String toolChoice, int maxOutputTokens,
            String runTag) {
        Map<String, Object> body = body(messages, runTag);
        body.put("tools", tools);
        body.put("parallel_tool_calls", false);
        body.put("tool_choice", TOOL_CHOICE_AUTO.equals(toolChoice) ? TOOL_CHOICE_AUTO
                : Map.of("type", FUNCTION, FUNCTION, Map.of("name", toolChoice)));
        return send(body, maxOutputTokens);
    }

    @Override
    public Reply structured(List<Map<String, Object>> messages, String schemaName, Map<String, Object> schema, int maxOutputTokens,
            String runTag) {
        Map<String, Object> body = body(messages, runTag);
        body.put("response_format", Map.of("type", "json_schema",
                "json_schema", Map.of("name", schemaName, "schema", schema, "strict", true)));
        return send(body, maxOutputTokens);
    }

    private Map<String, Object> body(List<Map<String, Object>> messages, String runTag) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("user", runTag);
        body.put("messages", messages);
        return body;
    }

    private Reply send(Map<String, Object> body, int maxOutputTokens) {
        body.put("max_completion_tokens", maxOutputTokens);
        if (settings.reasoningEffort() != null && !settings.reasoningEffort().isBlank()) {
            body.put("reasoning_effort", settings.reasoningEffort());
        }
        if (settings.temperature() != null) {
            body.put("temperature", settings.temperature());
        }
        String payload = json.writeValueAsString(body);
        long startedAt = System.nanoTime();
        JsonNode response;
        try {
            response = post(payload);
        } catch (ResourceAccessException e) {
            if (timedOut(e)) {
                throw failure(e);
            }
            log.warn("сетевой сбой запроса к LLM, повтор: {}", rootCause(e));
            startedAt = System.nanoTime();
            response = retry(payload);
        } catch (RestClientException e) {
            throw failure(e);
        }
        return reply(response, (System.nanoTime() - startedAt) / 1e9);
    }

    /**
     * Один повтор — только когда запрос не дошёл или связь оборвалась (например, TLS-рукопожатие). Отказ API и
     * истёкший срок ответа не повторяем: запрос мог быть выполнен и оплачен.
     */
    private JsonNode retry(String payload) {
        try {
            return post(payload);
        } catch (RestClientException e) {
            throw failure(e);
        }
    }

    private JsonNode post(String payload) {
        return http.post().uri("/chat/completions").contentType(MediaType.APPLICATION_JSON).body(payload).retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> {
                    throw new DiagnosisException(RunErrorCode.LLM_FAILED, "LLM отклонила запрос: HTTP " + response.getStatusCode().value()
                            + errorType(response));
                })
                .body(JsonNode.class);
    }

    /** Тип ошибки из ответа провайдера. Сам текст не берём: в нём бывают ключ и куски запроса. */
    private String errorType(ClientHttpResponse response) throws IOException {
        try {
            JsonNode error = json.readTree(response.getBody()).path("error");
            String type = error.path("code").isString() ? error.path("code").asString() : error.path("type").asString("");
            return type.matches("[A-Za-z0-9_.-]{1,60}") ? " (" + type + ")" : "";
        } catch (JacksonException e) {
            return "";
        }
    }

    private static boolean timedOut(Throwable e) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
        return cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException);
    }

    private static DiagnosisException failure(RestClientException e) {
        return timedOut(e) ? new DiagnosisException(RunErrorCode.LLM_TIMEOUT, "LLM не ответила в срок", e)
                : new DiagnosisException(RunErrorCode.LLM_FAILED, "LLM недоступна (" + rootCause(e) + ")", e);
    }

    private static String rootCause(Throwable e) {
        return NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName();
    }

    private static Reply reply(JsonNode response, double seconds) {
        JsonNode choice = response == null ? null : response.path("choices").get(0);
        if (choice == null) {
            throw new DiagnosisException(RunErrorCode.LLM_BAD_ANSWER, "в ответе LLM нет choices");
        }
        JsonNode message = choice.path("message");
        List<ToolRequest> requests = new ArrayList<>();
        for (JsonNode call : message.path("tool_calls")) {
            requests.add(new ToolRequest(call.path("id").asString(), call.path(FUNCTION).path("name").asString(),
                    call.path(FUNCTION).path("arguments").asString()));
        }
        String content = message.path("content").asString("");
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        assistant.put("content", content);
        if (!requests.isEmpty()) {
            assistant.put("tool_calls", requests.stream().map(r -> Map.of("id", r.id(), "type", FUNCTION,
                    FUNCTION, Map.of("name", r.name(), "arguments", r.arguments()))).toList());
        }
        JsonNode usage = response.path("usage");
        return new Reply(assistant, content, requests, new TokenUsage(usage.path("prompt_tokens").asLong(0),
                usage.path("prompt_tokens_details").path("cached_tokens").asLong(0), usage.path("completion_tokens").asLong(0), 1),
                choice.path("finish_reason").asString(""), seconds);
    }
}
