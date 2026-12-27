package ru.vkr.rca.app.infrastructure.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.TokenUsage;

@ExtendWith(OutputCaptureExtension.class)
class OpenAiLlmGatewayTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
    private HttpServer server;
    private OpenAiLlmGateway llm;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        llm = new OpenAiLlmGateway(TestData.props("http://localhost:" + server.getAddress().getPort(), "unused"), JSON);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void answer(HttpHandler handler) {
        server.createContext("/chat/completions", exchange -> {
            requests.add(JSON.readTree(exchange.getRequestBody()));
            handler.handle(exchange);
        });
    }

    private void answer(int status, String body) {
        answer(exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private LlmGateway.Reply chat() {
        return llm.chat(List.of(Map.of("role", "user", "content", "hi")), List.of(), "final_answer", 50, "run-1");
    }

    private void assertFailure(RunErrorCode code, String message) {
        assertThatThrownBy(this::chat).isInstanceOfSatisfying(DiagnosisException.class, e -> assertThat(e.code()).isEqualTo(code)).hasMessage(message);
    }

    @Test
    void sendsLimitsAndReadsUsage() {
        answer(200, """
                {"choices":[{"finish_reason":"tool_calls","message":{"content":null,"tool_calls":[{"id":"c1","type":"function",
                "function":{"name":"final_answer","arguments":"{}"}}]}}],
                "usage":{"prompt_tokens":10,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":4}}}""");
        LlmGateway.Reply reply = chat();
        assertThat(reply.usage()).isEqualTo(new TokenUsage(10, 4, 3, 1));
        assertThat(reply.toolRequests()).containsExactly(new LlmGateway.ToolRequest("c1", "final_answer", "{}"));
        assertThat(reply.content()).isEmpty();
        JsonNode sent = requests.getFirst();
        assertThat(sent.get("max_completion_tokens").asInt()).isEqualTo(50);
        assertThat(sent.get("user").asString()).isEqualTo("run-1");
        assertThat(sent.get("reasoning_effort").asString()).isEqualTo("low");
        assertThat(sent.has("temperature")).isFalse();
        assertThat(sent.at("/tool_choice/function/name").asString()).isEqualTo("final_answer");
    }

    @Test
    void rejectionIsNotRetriedAndProviderTextStaysInside(CapturedOutput output) {
        answer(401, "{\"error\":{\"message\":\"Incorrect API key provided: secret-key\",\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}}");
        assertThatThrownBy(this::chat).hasMessage("LLM отклонила запрос: HTTP 401 (invalid_api_key)");
        assertThat(requests).hasSize(1);
        assertThat(output).doesNotContain("secret-key");
    }

    @Test
    void htmlErrorPageIsNotShown() {
        answer(502, "<html>upstream 10.0.0.1</html>");
        assertFailure(RunErrorCode.LLM_FAILED, "LLM отклонила запрос: HTTP 502");
    }

    /** Запрос мог быть выполнен и оплачен. */
    @Test
    void timeoutIsNotRetried() {
        answer(exchange -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        assertFailure(RunErrorCode.LLM_TIMEOUT, "LLM не ответила в срок");
        assertThat(requests).hasSize(1);
    }

    @Test
    void droppedConnectionIsRetriedOnce() {
        answer(exchange -> {
            if (requests.size() == 1) {
                exchange.close();
                return;
            }
            byte[] bytes = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        assertThat(chat().content()).isEqualTo("ok");
        assertThat(requests).hasSize(2);
    }

    @Test
    void answerWithoutChoicesIsABadAnswer() {
        answer(200, "{\"choices\":[]}");
        assertFailure(RunErrorCode.LLM_BAD_ANSWER, "в ответе LLM нет choices");
    }
}
