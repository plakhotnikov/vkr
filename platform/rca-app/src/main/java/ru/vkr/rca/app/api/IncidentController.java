package ru.vkr.rca.app.api;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.IncidentsApi;
import ru.vkr.rca.app.api.generated.model.IncidentDetails;
import ru.vkr.rca.app.api.generated.model.IncidentSummary;
import ru.vkr.rca.app.application.IncidentService;

@RestController
class IncidentController implements IncidentsApi {

    private final IncidentService incidents;
    private final IncidentApiMapper mapper;

    IncidentController(IncidentService incidents, IncidentApiMapper mapper) {
        this.incidents = incidents;
        this.mapper = mapper;
    }

    @Override
    public List<IncidentSummary> listIncidents(Instant since) {
        return mapper.summaries(incidents.findSince(since));
    }

    @Override
    public IncidentDetails getIncident(String id) {
        return mapper.details(incidents.details(id));
    }
}
