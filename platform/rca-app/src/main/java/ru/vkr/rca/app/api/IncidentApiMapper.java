package ru.vkr.rca.app.api;

import java.util.List;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import ru.vkr.rca.app.api.generated.model.AlertmanagerAlert;
import ru.vkr.rca.app.api.generated.model.IncidentDetails;
import ru.vkr.rca.app.api.generated.model.IncidentSummary;
import ru.vkr.rca.app.api.generated.model.WebhookResult;
import ru.vkr.rca.app.application.IncidentService;
import ru.vkr.rca.app.application.NotificationResult;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;

/** Алерты и инциденты ↔ модели API. */
@Mapper(uses = RunApiMapper.class)
interface IncidentApiMapper {

    IncidentDetails details(IncidentService.Details details);

    List<IncidentSummary> summaries(List<Incident> incidents);

    IncidentSummary summary(Incident incident);

    /** «Алерт:сервис». */
    default String label(Alert alert) {
        return alert.name() + ":" + alert.service().orElse("?");
    }

    List<Alert> alerts(List<AlertmanagerAlert> alerts);

    @Mapping(target = "name", expression = "java(alert.labels().getOrDefault(\"alertname\", \"?\"))")
    @Mapping(target = "severity", expression = "java(alert.labels().get(\"severity\"))")
    @Mapping(target = "status", source = "status.value")
    Alert alert(AlertmanagerAlert alert);

    @Mapping(target = "status", source = "outcome")
    @Mapping(target = "incident", source = "incidentId")
    WebhookResult webhookResult(NotificationResult result);
}
