package ru.vkr.rca.app.application;

import java.time.Instant;

import ru.vkr.rca.app.domain.run.RunOptions;

/**
 * Запуск по запросу. Источник инцидента — ровно один: {@code incidentId}, {@code service} или {@code fromAlertmanager}.
 *
 * @param at начало инцидента для ручного запуска; null — сейчас
 * @param strategy null — по умолчанию
 * @param scenario id карточки: ответ сравнивается с эталоном; null — без оценки
 * @param series метка серии экспериментов: по ней строится сводка
 */
public record InvestigationCommand(String incidentId, String service, Instant at, boolean fromAlertmanager, String strategy, String scenario,
        String series, RunOptions options) {
}
