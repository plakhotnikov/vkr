package ru.vkr.rca.app.diagnosis.oneshot;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Component;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.DiagnosisStrategy;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.DigestPreparation;
import ru.vkr.rca.app.diagnosis.digest.PreparedDigest;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect;
import ru.vkr.rca.app.domain.run.RunLimits;
import ru.vkr.rca.app.domain.run.StopReason;

/**
 * Однократная диагностика (docs/4.4, схема S4): данные через MCP → сигналы → подозреваемые →
 * упаковка в лимит → один запрос к LLM с JSON по схеме H → проверка ссылок.
 *
 * <ul>
 * <li>S1 — только правила: топ-3 подозреваемых = ответ, без LLM, без причины и рекомендаций;</li>
 * <li>S3 — однократная без графа: подозреваемые по странности;</li>
 * <li>S4 — однократная с графом: «самый глубокий странный».</li>
 * </ul>
 */
@Component
public class OneShotInvestigator implements DiagnosisStrategy {

    static final String PROMPT_VERSION = "oneshot-v1";

    private static final String RULES_ONLY = "S1";
    private static final String WITHOUT_GRAPH = "S3";
    private static final String WITH_GRAPH = "S4";
    private static final int ANSWER_SIZE = 3;

    private final SingleRequest llm;
    private final DigestPreparation digests;
    private final RcaProperties props;

    OneShotInvestigator(SingleRequest llm, DigestPreparation digests, RcaProperties props) {
        this.llm = llm;
        this.digests = digests;
        this.props = props;
    }

    @Override
    public Set<String> ids() {
        return Set.of(RULES_ONLY, WITHOUT_GRAPH, WITH_GRAPH);
    }

    @Override
    public DiagnosisResult diagnose(DiagnosisRequest request, RunJournal journal) {
        long maxInputTokens = request.options().maxInputTokensOr(props.oneShot().maxInputTokens());
        RunLimits limits = RunLimits.singleRequest(maxInputTokens, props.limits().maxTime(), props.oneShot().maxOutputTokens());
        boolean useGraph = !WITHOUT_GRAPH.equals(request.strategy());
        if (RULES_ONLY.equals(request.strategy())) {
            journal.begin(null, null, limits);
            return DiagnosisResult.answered(StopReason.RULES, rulesAnswer(digests.suspects(request, useGraph, journal)), null);
        }
        journal.begin(llm.model(), PROMPT_VERSION, limits);
        PreparedDigest digest = digests.prepare(request, useGraph, maxInputTokens, journal);
        return llm.ask(request, DigestPreparation.SYSTEM_PROMPT, digest.user(), digest.estimatedTokens(), digest.referenceTexts(), journal);
    }

    /** S1: топ-3 подозреваемых — три гипотезы, без причины и рекомендаций. */
    static Answer rulesAnswer(List<Suspect> suspects) {
        return new Answer(suspects.stream().limit(ANSWER_SIZE).map(s -> new Hypothesis(null, s.service(), null, null,
                String.format(Locale.ROOT, "rule-based rank=%.2f anomaly=%.2f", s.rank(), s.anomaly()), List.of(), List.of())).toList(), List.of());
    }
}
