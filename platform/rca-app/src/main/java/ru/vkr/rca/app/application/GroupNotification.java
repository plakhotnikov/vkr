package ru.vkr.rca.app.application;

import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.domain.incident.Alert;

/**
 * Уведомление Alertmanager по группе.
 *
 * @param resolved погасла вся группа
 * @param alerts все алерты уведомления, включая погасшие
 * @param payload уведомление целиком — в журнал webhook
 */
public record GroupNotification(String groupKey, boolean resolved, List<Alert> alerts, Map<String, Object> payload) {
}
