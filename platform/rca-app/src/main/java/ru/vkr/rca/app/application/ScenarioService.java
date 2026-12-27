package ru.vkr.rca.app.application;

import java.util.List;

import org.springframework.stereotype.Service;

import ru.vkr.rca.app.application.error.NotFoundException;
import ru.vkr.rca.app.domain.evaluation.ScenarioCard;
import ru.vkr.rca.app.infrastructure.scenario.ScenarioCards;

@Service
public class ScenarioService {

    private final ScenarioCards cards;

    ScenarioService(ScenarioCards cards) {
        this.cards = cards;
    }

    public List<String> ids() {
        return cards.ids();
    }

    public ScenarioCard get(String id) {
        return cards.find(id).orElseThrow(() -> new NotFoundException("карточки", id));
    }
}
