package ru.vkr.rca.app.application;

import java.util.Locale;

/**
 * Что сделало уведомление.
 *
 * @param incidentId null — у группы нет инцидента
 * @param lateAlerts сколько поздних алертов дописано
 */
public record NotificationResult(Outcome outcome, String incidentId, int lateAlerts) {

    public enum Outcome {
        /** Создан инцидент. */
        CREATED,
        /** Повтор по известному инциденту; могли добавиться поздние алерты. */
        DUPLICATE,
        /** Группа погасла. */
        RESOLVED,
        /** Горящих алертов в уведомлении нет. */
        IGNORED;

        String code() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
