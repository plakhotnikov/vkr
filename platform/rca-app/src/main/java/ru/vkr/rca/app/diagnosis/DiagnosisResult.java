package ru.vkr.rca.app.diagnosis;

import java.util.List;

import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.ReferenceCheck;
import ru.vkr.rca.app.domain.run.RunError;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.StopReason;

/**
 * Итог диагностики.
 *
 * @param answer null — ответа нет
 * @param referenceChecks null — ссылки не проверялись
 * @param error null — запуск удачный
 */
public record DiagnosisResult(StopReason stopReason, Answer answer, List<ReferenceCheck> referenceChecks, RunError error) {

    public static DiagnosisResult answered(StopReason reason, Answer answer, List<ReferenceCheck> referenceChecks) {
        return new DiagnosisResult(reason, answer, referenceChecks, null);
    }

    public static DiagnosisResult unanswered(StopReason reason) {
        return new DiagnosisResult(reason, null, null, null);
    }

    public static DiagnosisResult failed(StopReason reason, RunErrorCode code, String message) {
        return new DiagnosisResult(reason, null, null, new RunError(code, message));
    }
}
