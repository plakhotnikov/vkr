package ru.vkr.rca.app.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import ru.vkr.rca.app.application.StrategyRegistry.NamedStrategy;
import ru.vkr.rca.app.application.error.ErrorCode;
import ru.vkr.rca.app.application.error.RejectedRequestException;
import ru.vkr.rca.app.application.error.TelemetryUnavailableException;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.domain.evaluation.ScenarioCard;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunOptions;
import ru.vkr.rca.app.domain.run.RunRecord;
import ru.vkr.rca.app.infrastructure.scenario.ScenarioCards;

/** Запуск расследования: сначала проверяется всё, что можно проверить, и только потом создаётся инцидент. */
@Service
public class InvestigationService {

    private final StrategyRegistry strategies;
    private final ScenarioCards cards;
    private final IncidentService incidents;
    private final TelemetryGateway telemetry;
    private final InvestigationRunner runner;
    private final Clock clock;

    InvestigationService(StrategyRegistry strategies, ScenarioCards cards, IncidentService incidents, TelemetryGateway telemetry,
            InvestigationRunner runner, Clock clock) {
        this.strategies = strategies;
        this.cards = cards;
        this.incidents = incidents;
        this.telemetry = telemetry;
        this.runner = runner;
        this.clock = clock;
    }

    public List<String> strategies() {
        return strategies.ids();
    }

    /**
     * Запускает стратегию и ждёт результата.
     *
     * @return протокол, в том числе неудачного эксперимента
     * @throws RejectedRequestException запрос неверный, в базе ничего не изменилось
     */
    public RunRecord investigate(InvestigationCommand command) {
        InvestigationRunner.Plan plan = plan(command);
        return runner.run(incident(command), plan);
    }

    /** Автоматический запуск по новому инциденту: стратегия по умолчанию. */
    RunRecord investigateAutomatically(String incidentId) {
        NamedStrategy strategy = strategies.find(null).orElseThrow();
        return runner.run(incidents.get(incidentId), new InvestigationRunner.Plan(strategy, RunOptions.DEFAULT, null, null));
    }

    private InvestigationRunner.Plan plan(InvestigationCommand command) {
        long sources = Stream.of(command.incidentId() != null, command.service() != null, command.fromAlertmanager()).filter(s -> s).count();
        if (sources != 1) {
            throw new RejectedRequestException(ErrorCode.INCIDENT_SOURCE_INVALID, null,
                    "нужен ровно один источник инцидента: incidentId, service или fromAlertmanager=true; указано: " + sources);
        }
        if (command.at() != null && command.service() == null) {
            throw new RejectedRequestException(ErrorCode.INCIDENT_SOURCE_INVALID, "at", "at применимо только вместе с service");
        }
        if (command.at() != null && command.at().isAfter(Instant.now(clock))) {
            throw new RejectedRequestException(ErrorCode.VALIDATION_FAILED, "at", "начало инцидента в будущем");
        }
        NamedStrategy strategy = strategies.find(command.strategy()).orElseThrow(() -> new RejectedRequestException(ErrorCode.UNKNOWN_STRATEGY,
                "strategy", "нет стратегии " + command.strategy() + ", есть: " + strategies.ids()));
        if (!strategy.implementation().supports(command.options().conditions())) {
            throw new RejectedRequestException(ErrorCode.UNSUPPORTED_CONDITIONS, "disabledSources",
                    "условия запуска (источники, граф) для " + strategy.id() + " не поддержаны");
        }
        return new InvestigationRunner.Plan(strategy, command.options(), card(command.scenario()), command.series());
    }

    private ScenarioCard card(String scenario) {
        return scenario == null ? null : cards.find(scenario).orElseThrow(
                () -> new RejectedRequestException(ErrorCode.UNKNOWN_SCENARIO, "scenario", "нет карточки " + scenario));
    }

    private Incident incident(InvestigationCommand command) {
        if (command.incidentId() != null) {
            return incidents.get(command.incidentId());
        }
        if (command.service() != null) {
            return incidents.registerManual(List.of(IncidentService.manualAlert(command.service(),
                    command.at() == null ? Instant.now(clock) : command.at())));
        }
        List<Alert> alerts = firingAlerts();
        if (alerts.isEmpty()) {
            throw new RejectedRequestException(ErrorCode.NO_ACTIVE_ALERTS, "fromAlertmanager", "активных алертов нет");
        }
        return incidents.registerManual(alerts);
    }

    private List<Alert> firingAlerts() {
        try {
            return telemetry.firingAlerts();
        } catch (RuntimeException e) {
            throw new TelemetryUnavailableException(e);
        }
    }
}
