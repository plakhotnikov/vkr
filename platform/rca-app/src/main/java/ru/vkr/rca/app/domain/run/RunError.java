package ru.vkr.rca.app.domain.run;

/**
 * Ошибка запуска.
 *
 * @param code null — запуск сделан до появления кодов (миграция V2)
 * @param message безопасное сообщение: без стека, телеметрии и ответа внешнего провайдера
 */
public record RunError(RunErrorCode code, String message) {
}
