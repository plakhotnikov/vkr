package ru.vkr.rca.app.diagnosis.port;

import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.domain.run.TokenUsage;

/**
 * Запросы к LLM. Сообщения, инструменты и схемы — JSON формата Chat Completions, поэтому карты:
 * стратегия сама считает их вес до отправки.
 */
public interface LlmGateway {

    /** {@code toolChoice}: модель сама решает, вызывать ли инструмент. */
    String TOOL_CHOICE_AUTO = "auto";

    String model();

    /**
     * Ответ одного запроса.
     *
     * @param message сообщение ассистента для продолжения диалога
     * @param usage расход этого запроса
     */
    record Reply(Map<String, Object> message, String content, List<ToolRequest> toolRequests, TokenUsage usage, String finishReason,
            double seconds) {
    }

    /** Вызов инструмента, который запросила модель. @param arguments JSON как есть, может быть битым */
    record ToolRequest(String id, String name, String arguments) {
    }

    /**
     * Диалог с инструментами.
     *
     * @param toolChoice {@link #TOOL_CHOICE_AUTO} или имя функции, вызов которой обязателен
     * @param runTag метка запуска: по ней LLM-прокси разносит затраты
     * @throws ru.vkr.rca.app.diagnosis.DiagnosisException провайдер отказал или не ответил
     */
    Reply chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools, String toolChoice, int maxOutputTokens, String runTag);

    /** Один ответ строго по JSON-схеме (docs/4.4, раздел 3). */
    Reply structured(List<Map<String, Object>> messages, String schemaName, Map<String, Object> schema, int maxOutputTokens, String runTag);
}
