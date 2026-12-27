package ru.vkr.rca.app.diagnosis.oneshot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.DiagnosisStrategy;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.DigestPrompt;
import ru.vkr.rca.app.diagnosis.oneshot.RawTelemetryReader.RawTelemetry;
import ru.vkr.rca.app.diagnosis.prompt.AnswerSchema;
import ru.vkr.rca.app.diagnosis.prompt.ChatMessages;
import ru.vkr.rca.app.diagnosis.prompt.TokenEstimator;
import ru.vkr.rca.app.domain.answer.CauseGroup;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.RunLimits;

/**
 * S2 — однократная «в лоб»: алерт, сырые ряды метрик и последние строки логов окна W, обрезка по
 * лимиту, один запрос к LLM. Ни нормы B, ни сигналов, ни подозреваемых, ни графа: разница S2 → S3
 * показывает пользу фильтрации.
 *
 * <p>Обрезка простая: метрики по порядку конфигурации — не больше своей доли лимита, логи — от новых
 * к старым, пока влезают.
 */
@Component
public class NaiveInvestigator implements DiagnosisStrategy {

    static final String PROMPT_VERSION = "naive-v1";

    /** Задание и правила — как у S3/S4 (docs/4.4, раздел 3), отличается только описание входа. */
    static final String SYSTEM_PROMPT = """
            You are an on-call SRE assistant diagnosing an incident in a microservice application running in
            Kubernetes. You get the firing alerts and raw telemetry of the incident window: metric time series
            per service and the latest log lines. The data is truncated to fit the limit.
            Data items are labelled [S1], [S2], ...

            Task: answer with 1-3 root-cause hypotheses, most likely first (JSON by the given schema).
            - The root cause is the service where the problem originates, not where symptoms show up.
              Errors and latency propagate from callees to callers: prefer the deepest anomalous service.
            - Cite item ids as evidence. Do not invent ids, services or data.
            - cause_group is one of: %s.
            - Recommendations: 1-3 per hypothesis, kind "check" or "fix", each with evidence ids. You never execute them.
            - In "missing" list data you lacked to be sure.
            """.formatted(String.join(", ", CauseGroup.codes()));

    private final SingleRequest llm;
    private final RawTelemetryReader telemetry;
    private final RcaProperties props;
    private final JsonMapper json;

    NaiveInvestigator(SingleRequest llm, RawTelemetryReader telemetry, RcaProperties props, JsonMapper json) {
        this.llm = llm;
        this.telemetry = telemetry;
        this.props = props;
        this.json = json;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S2");
    }

    @Override
    public DiagnosisResult diagnose(DiagnosisRequest request, RunJournal journal) {
        long maxInputTokens = request.options().maxInputTokensOr(props.oneShot().maxInputTokens());
        journal.begin(llm.model(), PROMPT_VERSION,
                RunLimits.singleRequest(maxInputTokens, props.limits().maxTime(), props.oneShot().maxOutputTokens()));
        long startedAt = System.nanoTime();
        RawTelemetry data = telemetry.read(request, journal);
        journal.toolsSeconds((System.nanoTime() - startedAt) / 1e9);

        String header = DigestPrompt.incidentHeader(request.incident(), data.sources());
        long fixedTokens = TokenEstimator.count(json.writeValueAsString(ChatMessages.singleRequest(SYSTEM_PROMPT, user(header, ""))))
                + TokenEstimator.count(json.writeValueAsString(AnswerSchema.ANSWER));
        if (fixedTokens >= maxInputTokens) {
            throw new DiagnosisException(RunErrorCode.LIMIT_TOO_SMALL,
                    "C_max=%d меньше обязательной части %d".formatted(maxInputTokens, fixedTokens));
        }
        Cut cut = cut(data, maxInputTokens - fixedTokens);
        String user = user(header, cut.text());
        long estimatedTokens = fixedTokens + cut.tokens();
        journal.context(new NaiveContext(data.sources(), fixedTokens, data.metrics().size(), cut.metrics(), data.logs().size(), cut.logs(), user,
                props.naive(), estimatedTokens));
        return llm.ask(request, SYSTEM_PROMPT, user, estimatedTokens, cut.referenceTexts(), journal);
    }

    private static String user(String header, String data) {
        return header + "\nRaw telemetry of the window W (cite ids as evidence):\n" + (data.isBlank() ? "(none)\n" : data);
    }

    /** Что вошло в лимит: текст, номер строки → строка, вес, число рядов и строк логов. */
    private record Cut(String text, Map<String, String> referenceTexts, long tokens, int metrics, int logs) {
    }

    private Cut cut(RawTelemetry data, long budget) {
        Map<String, String> taken = new LinkedHashMap<>();
        long used = take(data.metrics(), taken, 0, (long) (budget * props.naive().metricsShare()));
        int metrics = taken.size();
        used = take(data.logs(), taken, used, budget);
        StringBuilder text = new StringBuilder();
        taken.values().forEach(row -> text.append(row).append('\n'));
        return new Cut(text.toString(), taken, used, metrics, taken.size() - metrics);
    }

    /** Берёт строки подряд до первой не влезшей: «в лоб» остальное отбрасывается. */
    private long take(List<String> lines, Map<String, String> taken, long alreadyUsed, long limit) {
        long used = alreadyUsed;
        for (String line : lines) {
            String id = "S" + (taken.size() + 1);
            String row = "[" + id + "] " + line;
            // Вес — строка внутри JSON: с экранированием кавычек и перевода строки.
            long tokens = TokenEstimator.count(json.writeValueAsString(row + "\n"));
            if (used + tokens > limit) {
                break;
            }
            used += tokens;
            taken.put(id, row);
        }
        return used;
    }
}
