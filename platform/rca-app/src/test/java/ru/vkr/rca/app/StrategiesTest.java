package ru.vkr.rca.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.agent.StepwiseInvestigator;
import ru.vkr.rca.app.holmes.HolmesInvestigator;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.mcp.TelemetryMcp;
import ru.vkr.rca.app.oneshot.ContextBuilder;
import ru.vkr.rca.app.oneshot.NaiveInvestigator;
import ru.vkr.rca.app.oneshot.OneShotInvestigator;
import ru.vkr.rca.app.run.RunConditions;
import ru.vkr.rca.app.run.RunOptions;

/** Стратегии S2, S4, S5, S6 без сети: LLM и MCP подменены. */
class StrategiesTest {

    private static final String ANSWER = """
            {"hypotheses":[{"service":"payment","cause_group":"code_error","subtype":"x","explanation":"y","evidence":["S1","R1"],
            "recommendations":[{"kind":"check","action":"logs","evidence":["R9"]}]}],"missing":[]}""";

    private final Incident inc = TestData.incident("i1");
    private final LlmClient llm = mock(LlmClient.class);
    private final TelemetryMcp mcp = mock(TelemetryMcp.class);

    @BeforeEach
    void telemetry() {
        when(llm.model()).thenReturn("m");
        when(mcp.callRaw(eq("get_signals"), any(), any(), any())).thenReturn(new TelemetryMcp.Result("""
                {"signals":[{"service":"payment","type":"span","score":0.9,"summary":"errors 0% -> 50%","source":"q"}],
                 "sources":{"logs":{"ok":false,"error":"down"}}}""", false));
        when(mcp.callRaw(eq("service_graph"), any(), any(), any())).thenReturn(new TelemetryMcp.Result("""
                {"edges":[{"client":"checkout","server":"payment","type":"sync","requests":10,"failed":5}]}""", false));
    }

    private static LlmClient.Reply reply(String content, LlmClient.ToolCall... calls) {
        return new LlmClient.Reply(Map.of("role", "assistant", "content", content), content, List.of(calls), 100, 0, 10, "stop", 0.1);
    }

    private static RunProtocol protocol(Incident inc) {
        RunProtocol p = new RunProtocol();
        p.runId = "r1";
        p.incident = inc;
        return p;
    }

    private ContextBuilder context() {
        return new ContextBuilder(mcp, TestData.props(""));
    }

    @Test
    @SuppressWarnings("unchecked")
    void s5StartsFromS4MessageAndRecordsHypothesesOfEachStep() {
        when(llm.structured(any(), any(), any(), anyInt(), any())).thenReturn(reply(ANSWER));
        RunProtocol s4 = protocol(inc);
        new OneShotInvestigator(llm, context(), TestData.props("")).diagnose(inc, "S4", RunOptions.DEFAULT, s4);

        when(mcp.openAiTools()).thenReturn(List.of(Map.of("type", "function", "function", Map.of("name", "query_logs", "description", "d",
                "parameters", Map.of("type", "object", "properties", Map.of("logql", Map.of("type", "string")), "required", List.of("logql"))))));
        when(mcp.call(eq("query_logs"), any(), any(), any())).thenReturn(new TelemetryMcp.Result("{\"lines\":[{\"svc\":\"payment\"}]}", false));
        List<List<Map<String, Object>>> sent = new ArrayList<>();
        when(llm.chat(any(), any(), any(), anyInt(), any())).thenAnswer(i -> {
            sent.add(List.copyOf((List<Map<String, Object>>) i.getArgument(0)));
            return sent.size() == 1 ? reply("", new LlmClient.ToolCall("c1", "query_logs", """
                    {"hypotheses":[{"service":"payment","cause_group":"code_error","subtype":"s","evidence":["S1"]}],
                     "next_check":"logs of payment","logql":"{a}"}"""))
                    : reply("", new LlmClient.ToolCall("c2", "final_answer", ANSWER));
        });
        RunProtocol s5 = protocol(inc);
        new StepwiseInvestigator(llm, mcp, context(), TestData.props("")).diagnose(inc, "S5", RunOptions.DEFAULT, s5);

        // Вход тот же, что у S4; ответа S4 в нём нет.
        assertThat(sent.getFirst()).hasSize(2);
        assertThat(sent.getFirst().get(1).get("content")).isEqualTo(s4.context.get("prompt"));
        // Гипотезы шага — в протоколе, до MCP доходят только параметры инструмента.
        assertThat((List<Map<String, Object>>) s5.steps.getFirst().get("hypotheses")).extracting(h -> h.get("service")).containsExactly("payment");
        assertThat(s5.steps.getFirst()).containsEntry("next_check", "logs of payment");
        verify(mcp).call("query_logs", Map.of("logql", "{a}"), inc, RunConditions.NONE);
        assertThat(s5.stopReason).isEqualTo("final_answer");
        // Ссылки на сигналы (S1) и вызовы (R1) существуют, R9 — выдумана.
        assertThat(s5.refCheck.getFirst()).containsEntry("exist", 2).containsEntry("unknown", List.of("R9"));
    }

    @Test
    void s5IsForcedToAnswerAtStepLimit() {
        when(mcp.openAiTools()).thenReturn(List.of(Map.of("type", "function", "function", Map.of("name", "t", "description", "", "parameters", Map.of()))));
        when(mcp.call(any(), any(), any(), any())).thenReturn(new TelemetryMcp.Result("{\"x\":1}", false));
        when(llm.chat(any(), any(), eq("auto"), anyInt(), any())).thenReturn(reply("", new LlmClient.ToolCall("c", "t", "{}")));
        when(llm.chat(any(), any(), eq("final_answer"), anyInt(), any())).thenReturn(reply("", new LlmClient.ToolCall("c", "final_answer", ANSWER)));
        RunProtocol p = protocol(inc);
        new StepwiseInvestigator(llm, mcp, context(), TestData.props("")).diagnose(inc, "S5", RunOptions.DEFAULT, p);
        assertThat(p.stopReason).isEqualTo("max_steps");
        assertThat(p.answer).isNotNull();
        assertThat(p.steps).hasSize(4);
    }

    @Test
    @SuppressWarnings("unchecked")
    void s2SendsRawDataWithoutSignalsAndSurvivesMissingSource() {
        when(mcp.callRaw(eq("query_metrics"), any(), any(), any())).thenReturn(new TelemetryMcp.Result("""
                {"series":[{"labels":{"container":"payment"},"points":[["12:01:00",0.5]]}]}""", false));
        when(mcp.callRaw(eq("query_logs"), any(), any(), any())).thenReturn(new TelemetryMcp.Result("{\"error\":\"source 'logs' is unavailable\"}", true));
        when(llm.structured(any(), any(), any(), anyInt(), any())).thenReturn(reply(ANSWER));
        RunProtocol p = protocol(inc);
        new NaiveInvestigator(llm, mcp, TestData.props("")).diagnose(inc, "S2", RunOptions.DEFAULT, p);
        ArgumentCaptor<List<Map<String, Object>>> sent = ArgumentCaptor.forClass(List.class);
        verify(llm).structured(sent.capture(), any(), any(), anyInt(), any());
        String user = String.valueOf(sent.getValue().get(1).get("content"));
        assertThat(user).contains("[S1] metric cpu payment: 12:01=0.5").contains("Unavailable data sources: logs").doesNotContain("Suspects");
        verify(mcp, never()).callRaw(eq("get_signals"), any(), any(), any());
        assertThat(p.stopReason).isEqualTo("final_answer");
    }

    @Test
    void s6TranslatesReportToAnswerFormat(@TempDir Path dir) throws Exception {
        Path script = Files.writeString(dir.resolve("ask.sh"), """
                #!/bin/sh
                echo '{"result":"Root cause: payment","prompt_tokens":500,"completion_tokens":20,"num_llm_calls":3,
                "tool_calls":[{"tool_name":"logs","description":"payment logs","result":{"status":"success","data":"error in payment"}}]}' > "$HOLMES_OUT"
                """);
        script.toFile().setExecutable(true);
        when(llm.structured(any(), any(), any(), anyInt(), any())).thenReturn(reply(ANSWER));
        HolmesInvestigator s6 = new HolmesInvestigator(llm, TestData.props(script.toString()));
        RunProtocol p = protocol(inc);
        s6.diagnose(inc, "S6", RunOptions.DEFAULT, p);
        // Затраты — HolmesGPT, перевод ответа отдельно.
        assertThat(p.inputTokens()).isEqualTo(500);
        assertThat(p.usage.get("llm_requests")).isEqualTo(3);
        assertThat(p.context.get("normalizer").toString()).contains("input_tokens=100");
        assertThat(p.calls.getFirst()).containsEntry("id", "R1");
        assertThat(p.answer).containsKey("hypotheses");
        RunOptions off = new RunOptions(null, null, null, null, new RunConditions(List.of("logs"), null));
        assertThatThrownBy(() -> s6.diagnose(inc, "S6", off, protocol(inc))).hasMessageContaining("не поддержаны");
    }

    @Test
    void idsDoNotOverlap() {
        assertThat(new OneShotInvestigator(llm, context(), TestData.props("")).ids()).isEqualTo(Set.of("S1", "S3", "S4"));
    }
}
