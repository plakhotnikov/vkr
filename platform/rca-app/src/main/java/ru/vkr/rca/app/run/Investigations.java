package ru.vkr.rca.app.run;

import java.util.Locale;

import org.springframework.stereotype.Component;

import ru.vkr.rca.app.agent.ProtocolStore;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.agent.StepwiseInvestigator;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.eval.Evaluator;
import ru.vkr.rca.app.eval.ScenarioCards;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.oneshot.OneShotInvestigator;

/**
 * Запуск стратегии по инциденту: S1 / S3 / S4 — однократные, S5 — пошаговый агент (прототип).
 * Если задан сценарий, ответ сравнивается с эталоном карточки и оценка пишется в протокол.
 */
@Component
public class Investigations {

    private final OneShotInvestigator oneShot;
    private final StepwiseInvestigator stepwise;
    private final ScenarioCards cards;
    private final ProtocolStore store;
    private final RcaProperties props;

    public Investigations(OneShotInvestigator oneShot, StepwiseInvestigator stepwise, ScenarioCards cards, ProtocolStore store,
            RcaProperties props) {
        this.oneShot = oneShot;
        this.stepwise = stepwise;
        this.cards = cards;
        this.store = store;
        this.props = props;
    }

    /**
     * @param maxInputTokens C_max (однократные) или лимит суммы входных токенов (S5); null — из конфигурации
     * @param maxSteps только S5
     * @param scenario id карточки или null
     */
    public RunProtocol run(Incident incident, String strategy, Long maxInputTokens, Integer maxSteps, String scenario) {
        String s = strategy == null ? props.autoStrategy() : strategy.toUpperCase(Locale.ROOT);
        var card = scenario == null ? null : cards.get(scenario).orElseThrow(() -> new IllegalArgumentException("нет карточки " + scenario));
        RunProtocol p;
        if (OneShotInvestigator.STRATEGIES.contains(s)) {
            p = oneShot.run(incident, s, maxInputTokens);
        } else if ("S5".equals(s)) {
            RcaProperties.Limits d = props.limits();
            p = stepwise.run(incident, new RcaProperties.Limits(maxSteps == null ? d.maxSteps() : maxSteps,
                    maxInputTokens == null ? d.maxInputTokens() : maxInputTokens, d.maxTime(), d.reserveTokens(), d.stallSteps(),
                    d.maxOutputTokens()));
        } else {
            throw new IllegalArgumentException("стратегия: S1 | S3 | S4 | S5");
        }
        if (card != null) {
            p.scenario = scenario;
            p.evaluation = Evaluator.evaluate(card, p.answer);
            store.saveRun(p);
        }
        return p;
    }
}
