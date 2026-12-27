package ru.vkr.rca.app.diagnosis.stepwise;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.PreparedDigest;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.diagnosis.port.LlmGateway.Reply;
import ru.vkr.rca.app.diagnosis.port.LlmGateway.ToolRequest;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.diagnosis.prompt.AnswerParser;
import ru.vkr.rca.app.diagnosis.prompt.AnswerSchema;
import ru.vkr.rca.app.diagnosis.prompt.ChatMessages;
import ru.vkr.rca.app.diagnosis.prompt.TokenEstimator;
import ru.vkr.rca.app.diagnosis.stepwise.StepTools.StepArguments;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.answer.ReferenceChecker;
import ru.vkr.rca.app.domain.run.RunLimits;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.StepCall;
import ru.vkr.rca.app.domain.run.StopReason;
import ru.vkr.rca.app.domain.run.ToolCall;

/**
 * Диалог одного запуска S5: шаги, вызовы инструментов, остановка.
 *
 * <p>Остановка (что раньше): {@code final_answer}; лимит шагов, токенов или времени; «топчется»
 * ({@link StallDetector}). Кроме первого случая, платформа требует итоговый ответ последним запросом из запаса.
 */
final class StepwiseDialog {

    private static final Logger log = LoggerFactory.getLogger(StepwiseDialog.class);
    private static final Pattern EMPTY_RESULT = Pattern.compile("\"(lines|traces|series|edges|result|signals)\":\\[]");
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };
    private static final int MAX_THOUGHT_CHARS = 1500;

    private final LlmGateway llm;
    private final TelemetryGateway telemetry;
    private final AnswerParser parser;
    private final JsonMapper json;
    private final DiagnosisRequest request;
    private final RunLimits limits;
    private final RunJournal journal;
    private final long startedAt;

    private final List<Map<String, Object>> messages = new ArrayList<>();
    /** Номер сигнала или вызова → текст: для проверки ссылок. */
    private final Map<String, String> referenceTexts = new LinkedHashMap<>();
    private final StallDetector stall;
    private int executedCalls;

    StepwiseDialog(LlmGateway llm, TelemetryGateway telemetry, AnswerParser parser, JsonMapper json, DiagnosisRequest request,
            RunLimits limits, RunJournal journal, long startedAt) {
        this.llm = llm;
        this.telemetry = telemetry;
        this.parser = parser;
        this.json = json;
        this.request = request;
        this.limits = limits;
        this.journal = journal;
        this.startedAt = startedAt;
        this.stall = new StallDetector(limits.stallSteps());
    }

    DiagnosisResult run(PreparedDigest digest) {
        List<Map<String, Object>> tools = new ArrayList<>(StepTools.withStepFields(telemetry.toolDefinitions()));
        tools.add(AnswerSchema.FINAL_TOOL);
        long toolsTokens = TokenEstimator.count(json.writeValueAsString(tools));
        messages.add(ChatMessages.system(StepwiseInvestigator.SYSTEM_PROMPT));
        messages.add(ChatMessages.user(digest.user()));
        referenceTexts.putAll(digest.referenceTexts());

        for (int step = 1; step <= limits.maxSteps(); step++) {
            long estimatedTokens = TokenEstimator.count(json.writeValueAsString(messages)) + toolsTokens;
            Optional<StopReason> forced = forcedStop(step, estimatedTokens);
            forced.ifPresent(reason -> messages.add(ChatMessages.user("Stop investigating (" + reason.code() + "). Call final_answer now.")));
            Reply reply = llm.chat(messages, tools, forced.isPresent() ? AnswerSchema.FINAL_TOOL_NAME : LlmGateway.TOOL_CHOICE_AUTO,
                    limits.maxOutputTokens(), request.runId());
            journal.usage(reply.usage());
            journal.llmSeconds(reply.seconds());
            messages.add(reply.message());

            StepProgress progress = new StepProgress();
            Optional<ToolRequest> finalAnswer;
            try {
                finalAnswer = executeCalls(step, reply, progress);
            } finally {
                journal.step(progress.toStep(step, estimatedTokens, reply));
            }
            if (finalAnswer.isPresent()) {
                return finish(finalAnswer.get(), forced.orElse(StopReason.FINAL_ANSWER));
            }
            if (reply.toolRequests().isEmpty()) {
                messages.add(ChatMessages.user("Continue with a tool call, or call final_answer."));
            }
            stall.step(progress.topHypothesis(), progress.newEvidence);
        }
        return DiagnosisResult.unanswered(StopReason.MAX_STEPS_NO_ANSWER);
    }

    private Optional<StopReason> forcedStop(int step, long estimatedTokens) {
        if (step == limits.maxSteps()) {
            return Optional.of(StopReason.MAX_STEPS);
        }
        if (journal.usage().inputTokens() + estimatedTokens + limits.reserveTokens() > limits.maxInputTokens()) {
            return Optional.of(StopReason.TOKEN_BUDGET);
        }
        if (Duration.ofNanos(System.nanoTime() - startedAt).compareTo(limits.maxTime()) > 0) {
            return Optional.of(StopReason.TIME_BUDGET);
        }
        return stall.stalled() ? Optional.of(StopReason.STALL) : Optional.empty();
    }

    /**
     * Выполняет вызовы шага. {@code parallel_tool_calls = false}: вызов один; если провайдер вернул больше — выполняем все.
     *
     * @return вызов {@code final_answer}, если модель его сделала
     */
    private Optional<ToolRequest> executeCalls(int step, Reply reply, StepProgress progress) {
        for (ToolRequest call : reply.toolRequests()) {
            if (AnswerSchema.FINAL_TOOL_NAME.equals(call.name())) {
                progress.calls.add(new StepCall(null, call.name(), null));
                return Optional.of(call);
            }
            execute(step, call, progress);
        }
        return Optional.empty();
    }

    private void execute(int step, ToolRequest call, StepProgress progress) {
        String id = "R" + ++executedCalls;
        long callStartedAt = System.nanoTime();
        Map<String, Object> arguments;
        ToolResult result;
        try {
            StepArguments parsed = StepTools.split(parse(call.arguments()));
            progress.accept(parsed);
            arguments = parsed.toolArguments();
            result = telemetry.call(call.name(), arguments, request.incident(), request.conditions());
        } catch (RuntimeException e) {
            // Модель видит ошибку и может исправить вызов; сбой одного инструмента запуск не обрывает.
            arguments = Map.of("raw", String.valueOf(call.arguments()));
            result = new ToolResult("tool error: " + e.getMessage(), true);
        }
        double seconds = (System.nanoTime() - callStartedAt) / 1e9;
        journal.toolsSeconds(seconds);
        journal.call(new ToolCall(id, step, call.name(), arguments, !result.error(), Math.round(seconds * 1000) / 1000.0,
                result.text().length(), result.text()));
        referenceTexts.put(id, json.writeValueAsString(arguments) + " " + result.text());
        progress.calls.add(new StepCall(id, call.name(), !result.error()));
        progress.newEvidence |= supportsTopHypothesis(result, progress);
        messages.add(ChatMessages.toolResult(call.id(), "[" + id + "] " + result.text()));
        log.info("шаг {}: {} {} -> {} символов, ошибка: {}", step, id, call.name(), result.text().length(), result.error());
    }

    private Map<String, Object> parse(String arguments) {
        return arguments == null || arguments.isBlank() ? Map.of() : json.readValue(arguments, JSON_OBJECT);
    }

    private static boolean supportsTopHypothesis(ToolResult result, StepProgress progress) {
        return !result.error() && !progress.hypotheses.isEmpty() && !isEmpty(result.text())
                && ReferenceChecker.mentions(result.text(), progress.hypotheses.getFirst().service());
    }

    /** Пустой ответ инструмента: нет строк, трасс, рядов или рёбер. */
    static boolean isEmpty(String text) {
        return EMPTY_RESULT.matcher(text).find() || text.equals("[]");
    }

    private DiagnosisResult finish(ToolRequest call, StopReason reason) {
        try {
            Answer answer = parser.parse(call.arguments());
            return DiagnosisResult.answered(reason, answer, ReferenceChecker.check(answer, referenceTexts));
        } catch (DiagnosisException e) {
            return DiagnosisResult.failed(reason, e.code(), e.getMessage());
        }
    }

    /** Что накопилось за шаг. */
    private static final class StepProgress {

        private final List<StepCall> calls = new ArrayList<>();
        private List<Hypothesis> hypotheses = List.of();
        private String nextCheck;
        private boolean newEvidence;

        void accept(StepArguments arguments) {
            if (!arguments.hypotheses().isEmpty()) {
                hypotheses = arguments.hypotheses();
            }
            if (arguments.nextCheck() != null) {
                nextCheck = arguments.nextCheck();
            }
        }

        String topHypothesis() {
            return hypotheses.isEmpty() ? null : hypotheses.getFirst().service() + "/" + hypotheses.getFirst().causeGroup();
        }

        RunStep toStep(int step, long estimatedTokens, Reply reply) {
            String thought = reply.content().isBlank() ? null
                    : reply.content().substring(0, Math.min(MAX_THOUGHT_CHARS, reply.content().length()));
            return new RunStep(step, reply.usage().inputTokens(), reply.usage().outputTokens(), estimatedTokens, thought, null, nextCheck,
                    calls.isEmpty() ? null : List.copyOf(calls), hypotheses.isEmpty() ? null : hypotheses);
        }
    }
}
