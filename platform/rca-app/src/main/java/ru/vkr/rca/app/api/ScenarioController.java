package ru.vkr.rca.app.api;

import java.util.List;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.ScenariosApi;
import ru.vkr.rca.app.api.generated.model.ScenarioCard;
import ru.vkr.rca.app.application.ScenarioService;

@RestController
class ScenarioController implements ScenariosApi {

    private final ScenarioService scenarios;
    private final ScenarioApiMapper mapper;

    ScenarioController(ScenarioService scenarios, ScenarioApiMapper mapper) {
        this.scenarios = scenarios;
        this.mapper = mapper;
    }

    @Override
    public List<String> listScenarios() {
        return scenarios.ids();
    }

    @Override
    public ScenarioCard getScenario(String id) {
        return mapper.card(scenarios.get(id));
    }
}
