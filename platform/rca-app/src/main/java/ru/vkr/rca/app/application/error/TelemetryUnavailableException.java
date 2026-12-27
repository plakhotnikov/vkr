package ru.vkr.rca.app.application.error;

/** Сервер телеметрии не ответил, а без него запрос не выполнить. */
public class TelemetryUnavailableException extends RuntimeException {

    public TelemetryUnavailableException(Throwable cause) {
        super("сервер телеметрии недоступен", cause);
    }
}
