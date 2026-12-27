package ru.vkr.rca.app.api;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.InvestigationsApi;
import ru.vkr.rca.app.api.generated.model.InvestigationResult;
import ru.vkr.rca.app.api.generated.model.StartInvestigationRequest;
import ru.vkr.rca.app.application.InvestigationService;

/** Запуск стратегий. Запуск синхронный: ответ приходит вместе с результатом. */
@RestController
class InvestigationController implements InvestigationsApi {

    private final InvestigationService investigations;
    private final RunApiMapper mapper;

    InvestigationController(InvestigationService investigations, RunApiMapper mapper) {
        this.investigations = investigations;
        this.mapper = mapper;
    }

    @Override
    public InvestigationResult startInvestigation(StartInvestigationRequest request) {
        return mapper.result(investigations.investigate(mapper.command(request)));
    }
}
