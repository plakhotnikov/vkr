package ru.vkr.rca.app.application.error;

/** Запрос отклонён: в базе ничего не изменилось. */
public class RejectedRequestException extends RuntimeException {

    private final ErrorCode code;
    private final String field;

    /** @param field поле запроса, из-за которого отказ; null — дело не в одном поле */
    public RejectedRequestException(ErrorCode code, String field, String message) {
        super(message);
        this.code = code;
        this.field = field;
    }

    public ErrorCode code() {
        return code;
    }

    public String field() {
        return field;
    }
}
