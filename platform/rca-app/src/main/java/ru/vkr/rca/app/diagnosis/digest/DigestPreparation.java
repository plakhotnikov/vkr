package ru.vkr.rca.app.diagnosis.digest;

import java.util.List;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.TelemetryCollector.Collected;
import ru.vkr.rca.app.diagnosis.prompt.AnswerSchema;
import ru.vkr.rca.app.diagnosis.prompt.ChatMessages;
import ru.vkr.rca.app.diagnosis.prompt.TokenEstimator;
import ru.vkr.rca.app.domain.answer.CauseGroup;
import ru.vkr.rca.app.domain.ranking.SuspectRanker;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Ranking;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect;
import ru.vkr.rca.app.domain.run.RunErrorCode;

/**
 * Подготовка данных инцидента (docs/4.4, разделы 1–2): сигналы и граф → подозреваемые → упаковка в
 * лимит. Общая часть S1, S3, S4 и старта S5: пошаговая начинает с того же сообщения, что S4, поэтому
 * разница между ними — польза шагов (решение 29).
 */
@Component
public class DigestPreparation {

    /** Инструкция однократной S3 и S4. Её вес входит в лимит и у S5 — иначе сообщения S4 и S5 разошлись бы. */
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
            """.formatted(String.join(", ", CauseGroup.codes()));

    /** Экранирование JSON добавляет к весу строк немного токенов: столько раз ужимаем бюджет, пока запрос не влезет. */
    private static final int SHRINK_ATTEMPTS = 5;
    private static final int SHRINK_MARGIN_TOKENS = 10;

    private final TelemetryCollector collector;
    private final RcaProperties.OneShot settings;
    private final JsonMapper json;

    DigestPreparation(TelemetryCollector collector, RcaProperties props, JsonMapper json) {
        this.collector = collector;
        this.settings = props.oneShot();
        this.json = json;
    }

    private record Ranked(Collected data, Ranking ranking, DigestContext context) {
    }

    /** Только отбор подозреваемых (S1). */
    public List<Suspect> suspects(DiagnosisRequest request, boolean useGraph, RunJournal journal) {
        return rank(request, useGraph, journal).ranking().suspects();
    }

    /**
     * Отбор подозреваемых и запрос не тяжелее {@code maxInputTokens}. Обязательная часть: инструкция, формат
     * ответа (схема H), алерты, подозреваемые, рёбра.
     *
     * @throws DiagnosisException данные не собрать или обязательная часть не влезает в лимит
     */
    public PreparedDigest prepare(DiagnosisRequest request, boolean useGraph, long maxInputTokens, RunJournal journal) {
        return pack(request, rank(request, useGraph, journal), maxInputTokens, journal);
    }

    private Ranked rank(DiagnosisRequest request, boolean useGraph, RunJournal journal) {
        long startedAt = System.nanoTime();
        Collected data;
        try {
            data = collector.collect(request, useGraph, journal);
        } finally {
            journal.toolsSeconds((System.nanoTime() - startedAt) / 1e9);
        }
        Ranking ranking = SuspectRanker.rank(request.incident().alertServices(), data.signals(), data.graph(), useGraph,
                new SuspectRanker.Params(settings.dDown(), settings.dUp(), settings.gamma(), settings.delta(), settings.topK(),
                        settings.noGraphThreshold(), settings.k8sStrong()));
        DigestContext context = DigestContext.of(data, ranking, settings);
        journal.context(context);
        return new Ranked(data, ranking, context);
    }

    private PreparedDigest pack(DiagnosisRequest request, Ranked ranked, long maxInputTokens, RunJournal journal) {
        String fixedPart = DigestPrompt.fixedPart(request.incident(), ranked.ranking(), ranked.data(), settings.edgeLimit());
        long fixedTokens = requestTokens(DigestPrompt.full(fixedPart, ""));
        DigestContext context = ranked.context().withFixedTokens(fixedTokens);
        journal.context(context);
        long budget = maxInputTokens - fixedTokens;
        if (budget <= 0) {
            throw new DiagnosisException(RunErrorCode.LIMIT_TOO_SMALL,
                    "C_max=%d меньше обязательной части %d".formatted(maxInputTokens, fixedTokens));
        }
        List<String> order = ranked.ranking().suspects().stream().map(Suspect::service).toList();
        ContextPacker.Packed packed = ContextPacker.pack(ranked.data().signals(), order, budget, TokenEstimator::count);
        String user = DigestPrompt.full(fixedPart, packed.text());
        long estimated = requestTokens(user);
        for (int i = 0; i < SHRINK_ATTEMPTS && estimated > maxInputTokens; i++) {
            budget -= estimated - maxInputTokens + SHRINK_MARGIN_TOKENS;
            packed = ContextPacker.pack(ranked.data().signals(), order, budget, TokenEstimator::count);
            user = DigestPrompt.full(fixedPart, packed.text());
            estimated = requestTokens(user);
        }
        journal.context(context.withPacking(new DigestContext.Packing(budget, packed.lines().size(),
                packed.lines().stream().filter(ContextPacker.Line::guaranteed).count(), packed.tokens(), estimated,
                packed.suspectsWithoutSignal(), user)));
        return new PreparedDigest(user, packed.refTexts(), estimated);
    }

    private long requestTokens(String user) {
        return TokenEstimator.count(json.writeValueAsString(ChatMessages.singleRequest(SYSTEM_PROMPT, user)))
                + TokenEstimator.count(json.writeValueAsString(AnswerSchema.ANSWER));
    }
}
