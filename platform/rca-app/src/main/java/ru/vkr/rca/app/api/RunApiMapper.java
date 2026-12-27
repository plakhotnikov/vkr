package ru.vkr.rca.app.api;

import java.util.List;
import java.util.Map;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import ru.vkr.rca.app.api.generated.model.ContextSummary;
import ru.vkr.rca.app.api.generated.model.InvestigationResult;
import ru.vkr.rca.app.api.generated.model.RunDetails;
import ru.vkr.rca.app.api.generated.model.RunSummary;
import ru.vkr.rca.app.api.generated.model.StartInvestigationRequest;
import ru.vkr.rca.app.application.InvestigationCommand;
import ru.vkr.rca.app.domain.run.RunConditions;
import ru.vkr.rca.app.domain.run.RunContext;
import ru.vkr.rca.app.domain.run.RunOptions;
import ru.vkr.rca.app.domain.run.RunRecord;

/** Запуски ↔ модели API. */
@Mapper(uses = JsonConversions.class)
interface RunApiMapper {

    @Mapping(target = "options", source = "request")
    InvestigationCommand command(StartInvestigationRequest request);

    @Mapping(target = "conditions", source = "request")
    RunOptions options(StartInvestigationRequest request);

    RunConditions conditions(StartInvestigationRequest request);

    @Mapping(target = "incident", source = "incident.id")
    @Mapping(target = "toolCalls", expression = "java(run.calls().size())")
    @Mapping(target = "refCheck", source = "referenceChecks")
    @Mapping(target = "error", source = "error.message")
    @Mapping(target = "errorCode", source = "error.code")
    InvestigationResult result(RunRecord run);

    /** Упаковки могло не быть (S1, S2, S6) — тогда 0. */
    @Mapping(target = "signalsTotal", expression = "java(context.signalsTotal())")
    @Mapping(target = "signalsPacked", expression = "java(context.signalsPacked() == null ? 0 : context.signalsPacked())")
    @Mapping(target = "sources", expression = "java(sources(context.sources()))")
    @Mapping(target = "suspects", expression = "java(suspects(context.suspects()))")
    ContextSummary contextSummary(RunContext context);

    Map<String, ru.vkr.rca.app.api.generated.model.SourceStatus> sources(
            Map<String, ru.vkr.rca.app.domain.run.SourceStatus> sources);

    List<ru.vkr.rca.app.api.generated.model.Suspect> suspects(List<ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect> suspects);

    @Mapping(target = "refCheck", source = "referenceChecks")
    @Mapping(target = "error", source = "error.message")
    @Mapping(target = "errorCode", source = "error.code")
    RunDetails details(RunRecord run);

    List<RunSummary> summaries(List<ru.vkr.rca.app.domain.run.RunSummary> runs);

    @Mapping(target = "disabledSources", source = "conditions.disabledSources")
    @Mapping(target = "topology", source = "conditions.topology")
    @Mapping(target = "error", source = "error.message")
    @Mapping(target = "errorCode", source = "error.code")
    RunSummary summary(ru.vkr.rca.app.domain.run.RunSummary run);
}
