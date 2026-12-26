package ru.vkr.rca.app.oneshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import ru.vkr.rca.app.agent.AnswerSchema;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.run.DiagnosisStrategy;
import ru.vkr.rca.app.run.RunOptions;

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

    public static final String PROMPT_VERSION = "oneshot-v1";

    public static final String SYSTEM_PROMPT = """
            You are an on-call SRE assistant diagnosing an incident in a microservice application running in
            Kubernetes. You get the firing alerts, suspect services ranked by simple rules, call graph edges
            between candidate services (when available) and anomaly signals selected from metrics, logs,
            traces and Kubernetes events: what differs in the incident window from the baseline hour before.
            Signals are labelled [S1], [S2], ...; score 1 means very anomalous.

            Task: answer with 1-3 root-cause hypotheses, most likely first (JSON by the given schema).
            - The root cause is the service where the problem originates, not where symptoms show up.
              Errors and latency propagate from callees to callers: prefer the deepest anomalous service.
            - The rule-based ranking is only a hint and can be wrong.
            - Cite signal ids as evidence. Do not invent ids, services or data.
            - cause_group is one of: %s.
            - Recommendations: 1-3 per hypothesis, kind "check" or "fix", each with evidence ids. You never execute them.
            - In "missing" list data you lacked to be sure.
            """.formatted(String.join(", ", AnswerSchema.CAUSE_GROUPS));

    private final LlmClient llm;
    private final ContextBuilder context;
    private final RcaProperties props;

    public OneShotInvestigator(LlmClient llm, ContextBuilder context, RcaProperties props) {
        this.llm = llm;
        this.context = context;
        this.props = props;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S1", "S3", "S4");
    }

    @Override
    public void diagnose(Incident incident, String strategy, RunOptions options, RunProtocol p) {
        RcaProperties.OneShot cfg = props.oneShot();
        long cMax = options.maxInputTokens() == null ? cfg.maxInputTokens() : options.maxInputTokens();
        boolean rulesOnly = "S1".equals(strategy);
        p.model = rulesOnly ? null : llm.model();
        p.promptVersion = rulesOnly ? null : PROMPT_VERSION;
        p.limits = new RcaProperties.Limits(1, cMax, props.limits().maxTime(), 0, 0, cfg.maxOutputTokens());

        ContextBuilder.Ranked ranked = context.rank(incident, !"S3".equals(strategy), options.conditions(), p);
        if (rulesOnly) {
            p.answer = rulesAnswer(ranked.ranking());
            p.stopReason = "rules";
            return;
        }
        ContextBuilder.Digest d = context.pack(incident, ranked, SYSTEM_PROMPT, cMax, p);
        SingleAnswer.ask(llm, ContextBuilder.messages(SYSTEM_PROMPT, d.user()), d.estimatedTokens(), d.refTexts(), p);
    }

    /** S1: топ-3 подозреваемых — три гипотезы, без причины и рекомендаций. */
    static Map<String, Object> rulesAnswer(SuspectRanker.Ranking ranking) {
        List<Map<String, Object>> hyps = new ArrayList<>();
        for (SuspectRanker.Suspect s : ranking.suspects().subList(0, Math.min(3, ranking.suspects().size()))) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("service", s.service());
            h.put("cause_group", null);
            h.put("explanation", String.format(Locale.ROOT, "rule-based rank=%.2f anomaly=%.2f", s.rank(), s.anomaly()));
            h.put("evidence", List.of());
            h.put("recommendations", List.of());
            hyps.add(h);
        }
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("hypotheses", hyps);
        a.put("missing", List.of());
        return a;
    }
}
