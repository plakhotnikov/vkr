package ru.vkr.rca.app.oneshot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.AnswerSchema;
import ru.vkr.rca.app.agent.RefChecker;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.llm.LlmClient;

/** Один запрос к LLM с ответом по схеме H (S2–S4): расход, разбор JSON, проверка ссылок. */
final class SingleAnswer {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private SingleAnswer() {
    }

    static void ask(LlmClient llm, List<Map<String, Object>> messages, long estimated, Map<String, String> refTexts, RunProtocol p) {
        LlmClient.Reply r = llm.structured(messages, "rca_answer", AnswerSchema.ANSWER, p.limits.maxOutputTokens(), p.runId);
        p.addUsage(r.inputTokens(), r.cachedInputTokens(), r.outputTokens());
        p.addTime("llm_seconds", r.seconds());
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("step", 1);
        step.put("input_tokens", r.inputTokens());
        step.put("estimated_input_tokens", estimated);
        step.put("output_tokens", r.outputTokens());
        step.put("finish_reason", r.finishReason());
        p.steps.add(step);
        if (r.content() == null || r.content().isBlank()) {
            p.stopReason = "no_answer";
            p.error = "пустой ответ LLM (finish_reason=" + r.finishReason() + ")";
            return;
        }
        p.stopReason = "final_answer";
        try {
            p.answer = JSON.readValue(r.content(), new TypeReference<Map<String, Object>>() {
            });
        } catch (RuntimeException e) {
            p.error = "broken final JSON: " + e.getMessage(); // решение 25: неудачный запуск, без повтора
            return;
        }
        p.refCheck = RefChecker.check(p.answer, refTexts);
    }
}
