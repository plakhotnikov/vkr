package ru.vkr.rca.app.api;

import org.mapstruct.Mapper;

import ru.vkr.rca.app.api.generated.model.ScenarioCard;

@Mapper
interface ScenarioApiMapper {

    ScenarioCard card(ru.vkr.rca.app.domain.evaluation.ScenarioCard card);
}
