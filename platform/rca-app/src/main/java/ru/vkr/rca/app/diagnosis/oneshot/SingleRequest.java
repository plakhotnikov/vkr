package ru.vkr.rca.app.diagnosis.oneshot;

import java.util.Map;

import org.springframework.stereotype.Component;

import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.diagnosis.prompt.AnswerParser;
import ru.vkr.rca.app.diagnosis.prompt.AnswerSchema;
import ru.vkr.rca.app.diagnosis.prompt.ChatMessages;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.ReferenceChecker;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.StopReason;

/** Один запрос к LLM с ответом по схеме H (S2–S4): расход, разбор, проверка ссылок. */
@Component
class SingleRequest {

    private final LlmGateway llm;
    private final AnswerParser parser;

    SingleRequest(LlmGateway llm, AnswerParser parser) {
        this.llm = llm;
        this.parser = parser;
    }

    String model() {
        return llm.model();
    }

    /**
     * @param estimatedTokens оценка запроса до отправки
     * @param referenceTexts номер данных → текст
     */
    DiagnosisResult ask(DiagnosisRequest request, String systemPrompt, String user, long estimatedTokens, Map<String, String> referenceTexts,
            RunJournal journal) {
        LlmGateway.Reply reply = llm.structured(ChatMessages.singleRequest(systemPrompt, user), AnswerSchema.NAME, AnswerSchema.ANSWER,
                journal.limits().maxOutputTokens(), request.runId());
        journal.usage(reply.usage());
        journal.llmSeconds(reply.seconds());
        journal.step(new RunStep(1, reply.usage().inputTokens(), reply.usage().outputTokens(), estimatedTokens, null, reply.finishReason(), null,
                null, null));
        if (reply.content() == null || reply.content().isBlank()) {
            return DiagnosisResult.failed(StopReason.NO_ANSWER, RunErrorCode.LLM_EMPTY_ANSWER,
                    "пустой ответ LLM (finish_reason=" + reply.finishReason() + ")");
        }
        try {
            Answer answer = parser.parse(reply.content());
            return DiagnosisResult.answered(StopReason.FINAL_ANSWER, answer, ReferenceChecker.check(answer, referenceTexts));
        } catch (DiagnosisException e) {
            return DiagnosisResult.failed(StopReason.FINAL_ANSWER, e.code(), e.getMessage());
        }
    }
}
