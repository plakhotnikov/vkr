package ru.vkr.rca.app.api;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.HealthApi;
import ru.vkr.rca.app.api.generated.model.Health;
import ru.vkr.rca.app.application.IncidentService;
import ru.vkr.rca.app.application.InvestigationService;
import ru.vkr.rca.app.config.RcaProperties;

@RestController
class HealthController implements HealthApi {

    private final IncidentService incidents;
    private final InvestigationService investigations;
    private final RcaProperties props;

    HealthController(IncidentService incidents, InvestigationService investigations, RcaProperties props) {
        this.incidents = incidents;
        this.investigations = investigations;
        this.props = props;
    }

    @Override
    public Health getHealth() {
        return new Health(true, incidents.countOpen(), props.autoInvestigate(), props.autoStrategy(), investigations.strategies());
    }
}
