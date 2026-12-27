package ru.vkr.rca.app.diagnosis.port;

import java.util.List;
import java.util.Map;

import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunConditions;

/** Инструменты сервера телеметрии. Окна инцидента и условия запуска добавляет реализация: модель их не видит. */
public interface TelemetryGateway {

    /** @param error источник или инструмент ответил отказом; {@code text} — его сообщение */
    record ToolResult(String text, boolean error) {
    }

    /** Инструменты в формате function tools Chat Completions. */
    List<Map<String, Object>> toolDefinitions();

    /** Вызов от имени модели: длинный результат обрезается. */
    ToolResult call(String tool, Map<String, Object> args, Incident incident, RunConditions conditions);

    /** Вызов платформы: результат целиком. */
    ToolResult callUnclipped(String tool, Map<String, Object> args, Incident incident, RunConditions conditions);

    /** Алерты, горящие сейчас. */
    List<Alert> firingAlerts();
}
