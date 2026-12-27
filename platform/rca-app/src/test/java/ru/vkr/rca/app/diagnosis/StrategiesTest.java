package ru.vkr.rca.app.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.port.HolmesGateway;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.diagnosis.port.LlmGateway.Reply;
import ru.vkr.rca.app.diagnosis.port.LlmGateway.ToolRequest;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunConditions;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.RunOptions;
import ru.vkr.rca.app.domain.run.StopReason;
import ru.vkr.rca.app.domain.run.TelemetrySource;
import ru.vkr.rca.app.domain.run.TokenUsage;

/** Стратегии S1–S6 на фиксированных данных: LLM, телеметрия и HolmesGPT подменены. */
@SpringJUnitConfig
class StrategiesTest {

    @Configuration
    @ComponentScan("ru.vkr.rca.app.diagnosis")
    static class Config {

        @Bean
        RcaProperties props() {
            return TestData.props();
        }

        @Bean
        JsonMapper json() {
            return JsonMapper.builder().build();
        }
    }

    private static final String ANSWER = """
            {"hypotheses":[{"service":"payment","cause_group":"code_error","subtype":"x","explanation":"y","evidence":["S1","R1"],
            "recommendations":[{"kind":"check","action":"logs","evidence":["R9"]}]}],"missing":[]}""";
    private static final ToolRequest FINAL = new ToolRequest("c", "final_answer", ANSWER);

    /** Промпты, снятые с кода до рефакторинга (спринт 3): тексты — часть версии промпта, меняться сами по себе не должны. */
    private static final JsonNode GOLDEN = JsonMapper.builder().build().readTree(TestData.resource("golden/prompts.json"));

    private final Incident incident = TestData.incident("inc-golden");
    /** Сообщения каждого запроса к LLM. */
    private final List<List<Map<String, Object>>> sent = new ArrayList<>();

    @Autowired
    List<DiagnosisStrategy> strategies;
    @MockitoBean
    LlmGateway llm;
    @MockitoBean
    TelemetryGateway telemetry;
    @MockitoBean
    HolmesGateway holmes;

    @BeforeEach
    void telemetry() {
        when(llm.model()).thenReturn("m");
        telemetryAnswers("get_signals", "signals");
        telemetryAnswers("service_graph", "graph");
        telemetryAnswers("query_metrics", "metrics");
        telemetryAnswers("query_logs", "logs");
        when(telemetry.toolDefinitions()).thenReturn(List.of(Map.of("type", "function", "function", Map.of("name", "query_logs", "description", "d",
                "parameters", Map.of("type", "object", "properties", Map.of("logql", Map.of("type", "string")), "required", List.of("logql"))))));
        when(telemetry.call(any(), any(), any(), any())).thenReturn(new ToolResult("{\"lines\":[{\"svc\":\"payment\"}]}", false));
    }

    private void telemetryAnswers(String tool, String fixture) {
        when(telemetry.callUnclipped(eq(tool), any(), any(), any())).thenReturn(new ToolResult(TestData.resource("fixtures/" + fixture + ".json"), false));
    }

    private void singleAnswer(String content) {
        doAnswer(call -> {
            sent.add(List.copyOf(call.getArgument(0)));
            return reply(content);
        }).when(llm).structured(any(), any(), any(), anyInt(), any());
    }

    /** Ответы диалога по порядку; последний повторяется. */
    private void dialog(Reply... replies) {
        doAnswer(call -> {
            sent.add(List.copyOf(call.getArgument(0)));
            return replies[Math.min(sent.size(), replies.length) - 1];
        }).when(llm).chat(any(), any(), any(), anyInt(), any());
    }

    private static Reply reply(String content, ToolRequest... requests) {
        return new Reply(Map.of("role", "assistant", "content", content), content, List.of(requests), new TokenUsage(100, 0, 10, 1), "stop", 0.1);
    }

    private DiagnosisResult diagnose(String strategy, RunJournal journal) {
        return diagnose(strategy, RunOptions.DEFAULT, journal);
    }

    private DiagnosisResult diagnose(String strategy, RunOptions options, RunJournal journal) {
        return strategy(strategy).diagnose(new DiagnosisRequest("r1", strategy, incident, options), journal);
    }

    private DiagnosisStrategy strategy(String id) {
        return strategies.stream().filter(s -> s.ids().contains(id)).findFirst().orElseThrow();
    }

    private void assertPrompt(String strategy) {
        assertThat(sent.getFirst().get(0)).containsEntry("role", "system").containsEntry("content", GOLDEN.at("/" + strategy + "/system").asString());
        assertThat(sent.getFirst().get(1)).containsEntry("role", "user").containsEntry("content", GOLDEN.at("/" + strategy + "/user").asString());
    }

    @Test
    void everyStrategyHasOneImplementation() {
        assertThat(strategies.stream().flatMap(s -> s.ids().stream())).containsExactlyInAnyOrder("S1", "S2", "S3", "S4", "S5", "S6");
    }

    @Test
    void s1AnswersByRulesWithoutLlm() {
        RunJournal journal = new RunJournal();
        DiagnosisResult result = diagnose("S1", journal);
        assertThat(result.stopReason()).isEqualTo(StopReason.RULES);
        assertThat(result.answer().hypotheses()).extracting(Hypothesis::service).containsExactly("payment", "cart", "checkout");
        assertThat(result.answer().hypotheses()).extracting(Hypothesis::causeGroup).containsOnlyNulls();
        assertThat(journal.model()).isNull();
        assertThat(journal.calls()).extracting("id").containsExactly("D1", "D2", "D3");
        verify(llm, never()).structured(any(), any(), any(), anyInt(), any());
    }

    @Test
    void singleRequestStrategiesKeepTheirPrompts() {
        singleAnswer(ANSWER);
        for (String strategy : List.of("S2", "S3", "S4")) {
            sent.clear();
            RunJournal journal = new RunJournal();
            DiagnosisResult result = diagnose(strategy, journal);
            assertPrompt(strategy);
            assertThat(result.stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
            assertThat(result.referenceChecks().getFirst().unknown()).containsExactly("R1", "R9");
            assertThat(journal.usage()).isEqualTo(new TokenUsage(100, 0, 10, 1));
            assertThat(journal.steps()).hasSize(1);
        }
    }

    @Test
    void s2SurvivesMissingSource() {
        when(telemetry.callUnclipped(eq("query_logs"), any(), any(), any())).thenReturn(new ToolResult("{\"error\":\"source 'logs' is unavailable\"}", true));
        singleAnswer(ANSWER);
        assertThat(diagnose("S2", new RunJournal()).stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
        assertThat(String.valueOf(sent.getFirst().get(1).get("content"))).contains("Unavailable data sources: logs (source 'logs' is unavailable)")
                .contains("[S1] metric cpu").doesNotContain("Suspects");
        verify(telemetry, never()).callUnclipped(eq("get_signals"), any(), any(), any());
    }

    @Test
    void s4WorksWithoutGraph() {
        when(telemetry.callUnclipped(eq("service_graph"), any(), any(), any())).thenThrow(new IllegalStateException("connection refused"));
        singleAnswer(ANSWER);
        RunJournal journal = new RunJournal();
        assertThat(diagnose("S4", journal).stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
        assertThat(String.valueOf(sent.getFirst().get(1).get("content"))).contains("service_graph (connection refused)")
                .contains("no call graph").doesNotContain("Call graph edges");
        assertThat(journal.context().sources().get("service_graph").ok()).isFalse();
    }

    @Test
    void s4AnswersOnEmptySignals() {
        when(telemetry.callUnclipped(eq("get_signals"), any(), any(), any())).thenReturn(new ToolResult("{\"signals\":[],\"sources\":{}}", false));
        singleAnswer(ANSWER);
        RunJournal journal = new RunJournal();
        assertThat(diagnose("S4", journal).stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
        assertThat(String.valueOf(sent.getFirst().get(1).get("content"))).endsWith("cite ids as evidence):\n(none)\n");
        assertThat(journal.context().signalsPacked()).isZero();
    }

    @Test
    void failedCollectionKeepsTheCallAndHidesTheCause() {
        when(telemetry.callUnclipped(eq("get_signals"), any(), any(), any())).thenThrow(new IllegalStateException("http://internal-host/secret"));
        RunJournal journal = new RunJournal();
        assertThatThrownBy(() -> diagnose("S4", journal)).isInstanceOfSatisfying(DiagnosisException.class, e -> {
            assertThat(e.code()).isEqualTo(RunErrorCode.TELEMETRY_FAILED);
            assertThat(e).hasMessageNotContaining("secret");
        });
        assertThat(journal.calls()).singleElement().satisfies(call -> assertThat(call.ok()).isFalse());
        assertThat(journal.limits()).isNotNull();
    }

    @Test
    void tooSmallLimitIsAFailedExperiment() {
        for (String strategy : List.of("S2", "S4")) {
            assertThatThrownBy(() -> diagnose(strategy, new RunOptions(100L, null, null), new RunJournal()))
                    .isInstanceOfSatisfying(DiagnosisException.class, e -> assertThat(e.code()).isEqualTo(RunErrorCode.LIMIT_TOO_SMALL));
        }
    }

    @Test
    void emptyAndBrokenAnswersAreFailedRuns() {
        singleAnswer(" ");
        assertThat(diagnose("S4", new RunJournal())).satisfies(result -> {
            assertThat(result.stopReason()).isEqualTo(StopReason.NO_ANSWER);
            assertThat(result.error().code()).isEqualTo(RunErrorCode.LLM_EMPTY_ANSWER);
        });
        singleAnswer("{\"hypotheses\":");
        assertThat(diagnose("S4", new RunJournal())).satisfies(result -> {
            assertThat(result.stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
            assertThat(result.answer()).isNull();
            assertThat(result.error().code()).isEqualTo(RunErrorCode.LLM_BAD_ANSWER);
        });
    }

    @Test
    void s5StartsFromS4MessageAndRecordsHypothesesOfEachStep() {
        dialog(reply("", new ToolRequest("c1", "query_logs", """
                {"hypotheses":[{"service":"payment","cause_group":"code_error","subtype":"s","evidence":["S1"]}],
                 "next_check":"logs of payment","logql":"{a}"}""")), reply("", FINAL));
        RunJournal journal = new RunJournal();
        DiagnosisResult result = diagnose("S5", journal);
        // Вход тот же, что у S4; ответа S4 в нём нет.
        assertThat(sent.getFirst()).hasSize(2);
        assertPrompt("S5");
        assertThat(GOLDEN.at("/S5/user")).isEqualTo(GOLDEN.at("/S4/user"));
        // Гипотезы шага — в протоколе, до телеметрии доходят только параметры инструмента.
        assertThat(journal.steps().getFirst().hypotheses()).extracting(Hypothesis::service).containsExactly("payment");
        assertThat(journal.steps().getFirst().nextCheck()).isEqualTo("logs of payment");
        verify(telemetry).call("query_logs", Map.of("logql", "{a}"), incident, RunConditions.NONE);
        assertThat(result.stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
        // Ссылки на сигналы (S1) и вызовы (R1) существуют, R9 — выдумана.
        assertThat(result.referenceChecks().getFirst().exist()).isEqualTo(2);
        assertThat(result.referenceChecks().getFirst().unknown()).containsExactly("R9");
    }

    @Test
    void s5IsForcedToAnswerAtStepLimit() {
        when(llm.chat(any(), any(), eq("auto"), anyInt(), any())).thenReturn(reply("", new ToolRequest("c", "query_logs", "{}")));
        when(llm.chat(any(), any(), eq("final_answer"), anyInt(), any())).thenReturn(reply("", FINAL));
        RunJournal journal = new RunJournal();
        DiagnosisResult result = diagnose("S5", journal);
        assertThat(result.stopReason()).isEqualTo(StopReason.MAX_STEPS);
        assertThat(result.answer()).isNotNull();
        assertThat(journal.steps()).hasSize(4);
    }

    @Test
    void s5StopsOnTokenBudgetAndStall() {
        dialog(reply("", FINAL));
        RunJournal unlimited = new RunJournal();
        diagnose("S5", unlimited);
        // Первый запрос влезает, но без запаса на итоговый ответ (reserveTokens = 1000).
        long limit = unlimited.steps().getFirst().estimatedInputTokens() + 500;
        assertThat(diagnose("S5", new RunOptions(limit, null, null), new RunJournal()).stopReason()).isEqualTo(StopReason.TOKEN_BUDGET);
        sent.clear();
        when(telemetry.call(any(), any(), any(), any())).thenReturn(new ToolResult("{\"lines\":[]}", false));
        Reply same = reply("", new ToolRequest("c", "query_logs", "{\"hypotheses\":[{\"service\":\"cart\",\"cause_group\":\"other\"}]}"));
        dialog(same, same, same, reply("", FINAL));
        assertThat(diagnose("S5", new RunOptions(null, 10, null), new RunJournal()).stopReason()).isEqualTo(StopReason.STALL);
    }

    /** Сбой инструмента модель видит и продолжает; сбой LLM обрывает запуск, но пройденные шаги остаются в журнале. */
    @Test
    void s5KeepsPartialJournalWhenLlmFails() {
        when(telemetry.call(any(), any(), any(), any())).thenThrow(new IllegalStateException("bad query"));
        when(llm.chat(any(), any(), any(), anyInt(), any())).thenReturn(reply("", new ToolRequest("c", "query_logs", "{\"logql\":\"x\"}")))
                .thenThrow(new DiagnosisException(RunErrorCode.LLM_FAILED, "LLM отклонила запрос: HTTP 500"));
        RunJournal journal = new RunJournal();
        assertThatThrownBy(() -> diagnose("S5", journal)).isInstanceOf(DiagnosisException.class);
        assertThat(journal.steps()).hasSize(1);
        assertThat(journal.usage().inputTokens()).isEqualTo(100);
        assertThat(journal.calls()).last().satisfies(call -> {
            assertThat(call.id()).isEqualTo("R1");
            assertThat(call.ok()).isFalse();
            assertThat(call.result()).isEqualTo("tool error: bad query");
        });
    }

    @Test
    void s6TranslatesReportToAnswerFormat() {
        List<String> questions = new ArrayList<>();
        when(holmes.investigate(any(), anyInt())).thenAnswer(call -> {
            questions.add(call.getArgument(0));
            return new HolmesGateway.Report("Root cause: payment", "stop", new TokenUsage(500, 0, 20, 3),
                    List.of(new HolmesGateway.Call("logs", "payment logs", true, "error in payment")));
        });
        singleAnswer(ANSWER);
        RunJournal journal = new RunJournal();
        DiagnosisResult result = diagnose("S6", journal);
        assertThat(questions).containsExactly(GOLDEN.at("/S6/question").asString());
        assertPrompt("S6");
        // Затраты — HolmesGPT, перевод ответа отдельно.
        assertThat(journal.usage()).isEqualTo(new TokenUsage(500, 0, 20, 3));
        assertThat(new TreeMap<String, Object>(JsonMapper.builder().build().convertValue(journal.context(), Map.class)))
                .containsKeys("prompt", "report", "finish_reason", "normalizer");
        assertThat(journal.calls()).extracting("id").containsExactly("R1");
        assertThat(result.answer().hypotheses()).hasSize(1);
        assertThat(result.stopReason()).isEqualTo(StopReason.FINAL_ANSWER);
    }

    @Test
    void s6DoesNotSupportConditions() {
        assertThat(strategy("S6").supports(new RunConditions(List.of(TelemetrySource.LOGS), null))).isFalse();
        assertThat(strategy("S6").supports(RunConditions.NONE)).isTrue();
        assertThat(strategy("S5").supports(new RunConditions(List.of(TelemetrySource.LOGS), null))).isTrue();
    }
}
