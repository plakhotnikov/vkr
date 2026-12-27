package ru.vkr.rca.app.api;

import java.util.List;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.RunsApi;
import ru.vkr.rca.app.api.generated.model.RunDetails;
import ru.vkr.rca.app.api.generated.model.RunSummary;
import ru.vkr.rca.app.application.RunService;
import ru.vkr.rca.app.domain.run.RunFilter;

@RestController
class RunController implements RunsApi {

    private final RunService runs;
    private final RunApiMapper mapper;

    RunController(RunService runs, RunApiMapper mapper) {
        this.runs = runs;
        this.mapper = mapper;
    }

    @Override
    public List<RunSummary> listRuns(String incident, String scenario, String strategy, String series) {
        return mapper.summaries(runs.find(new RunFilter(incident, scenario, strategy, series)));
    }

    @Override
    public RunDetails getRun(String id) {
        return mapper.details(runs.get(id));
    }
}
