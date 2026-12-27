package ru.vkr.rca.app.diagnosis;

import ru.vkr.rca.app.domain.run.RunErrorCode;

/**
 * Эксперимент не удался. Сообщение сохраняется в протоколе и уходит клиенту, поэтому в нём нет
 * телеметрии и ответа внешнего провайдера; исходная ошибка — в {@code cause}.
 */
public class DiagnosisException extends RuntimeException {

    private final RunErrorCode code;

    public DiagnosisException(RunErrorCode code, String safeMessage) {
        this(code, safeMessage, null);
    }

    public DiagnosisException(RunErrorCode code, String safeMessage, Throwable cause) {
        super(safeMessage, cause);
        this.code = code;
    }

    public RunErrorCode code() {
        return code;
    }
}
