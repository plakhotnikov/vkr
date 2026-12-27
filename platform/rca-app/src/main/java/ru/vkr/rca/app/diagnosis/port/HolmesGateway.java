package ru.vkr.rca.app.diagnosis.port;

import java.util.List;

import ru.vkr.rca.app.domain.run.TokenUsage;

/** Внешний агент HolmesGPT. */
public interface HolmesGateway {

    /** @throws ru.vkr.rca.app.diagnosis.DiagnosisException агент не запустился, завершился с ошибкой или не уложился в срок */
    Report investigate(String question, int maxSteps);

    /** @param text ответ текстом; пусто — ответа нет */
    record Report(String text, String finishReason, TokenUsage usage, List<Call> calls) {
    }

    record Call(String tool, String description, boolean ok, String result) {
    }
}
