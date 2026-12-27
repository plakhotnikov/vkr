package ru.vkr.rca.app.domain.run;

import java.util.List;

import ru.vkr.rca.app.domain.answer.Hypothesis;

/**
 * Шаг запуска — один запрос к LLM.
 *
 * @param estimatedInputTokens оценка токенизатором до отправки
 * @param thought текст модели рядом с вызовом инструмента
 * @param finishReason только у однократных
 * @param nextCheck что проверяет вызов шага (S5)
 * @param hypotheses H_k — гипотезы после шага (S5); null — модель их не дала
 */
public record RunStep(int step, long inputTokens, long outputTokens, Long estimatedInputTokens, String thought, String finishReason,
        String nextCheck, List<StepCall> toolCalls, List<Hypothesis> hypotheses) {

    public boolean hasHypotheses() {
        return hypotheses != null && !hypotheses.isEmpty();
    }
}
