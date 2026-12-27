package ru.vkr.rca.app.diagnosis.holmes;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.DiagnosisResult;
import ru.vkr.rca.app.diagnosis.DiagnosisStrategy;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.digest.DigestPrompt;
import ru.vkr.rca.app.diagnosis.port.HolmesGateway;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.diagnosis.prompt.AnswerParser;
import ru.vkr.rca.app.diagnosis.prompt.AnswerSchema;
import ru.vkr.rca.app.diagnosis.prompt.ChatMessages;
import ru.vkr.rca.app.domain.answer.Answer;
import ru.vkr.rca.app.domain.answer.CauseGroup;
import ru.vkr.rca.app.domain.answer.ReferenceChecker;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunConditions;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.RunLimits;
import ru.vkr.rca.app.domain.run.StopReason;
import ru.vkr.rca.app.domain.run.ToolCall;

/**
 * S6 — внешний агент HolmesGPT на том же инциденте (docs/4.4, раздел 6). Свой ответ он пишет текстом;
 * отдельный запрос к LLM переводит его в формат H — только перевод, без своей диагностики (решение 58).
 *
 * <p>Затраты в протоколе — самого HolmesGPT; перевод учитывается отдельно ({@code context.normalizer}).
 * Лимит — только {@code --max-steps} (решение 34). Окно W передаётся текстом: запретить HolmesGPT
 * смотреть дальше мы не можем.
 */
@Component
public class HolmesInvestigator implements DiagnosisStrategy {

    static final String PROMPT_VERSION = "holmes-h-v1";

    static final String NORMALIZER_PROMPT = """
            You convert an incident investigation report written by another tool into a fixed JSON format.
            Only translate what the report says. Do not diagnose, do not add, drop, correct or re-rank anything.
            - hypotheses: root causes in the order the report ranks them, at most 3. If the report names a single
              cause, return one hypothesis. If it names none, return an empty list.
            - service: the service the report blames, in the spelling of the telemetry (e.g. "product-catalog").
              If the report blames a dependency or component, use its name.
            - cause_group: the closest of: %s. Use "other" if the report gives no cause.
            - evidence: ids of the tool calls listed below (R1, R2, ...) that the report clearly relies on for this
              hypothesis; an empty list if unclear.
            - recommendations: only those in the report; "fix" changes the system, "check" gathers information.
            - missing: data the report says was unavailable.
            """.formatted(String.join(", ", CauseGroup.codes()));

    private static final int MAX_STORED_RESULT_CHARS = 6000;
    private static final int MAX_INDEXED_DESCRIPTION_CHARS = 300;

    private final HolmesGateway holmes;
    private final LlmGateway llm;
    private final AnswerParser parser;
    private final RcaProperties props;

    HolmesInvestigator(HolmesGateway holmes, LlmGateway llm, AnswerParser parser, RcaProperties props) {
        this.holmes = holmes;
        this.llm = llm;
        this.parser = parser;
        this.props = props;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S6");
    }

    /** У HolmesGPT свои подключения к источникам: отключить их условием запуска нельзя. */
    @Override
    public boolean supports(RunConditions conditions) {
        return conditions.unrestricted();
    }

    @Override
    public DiagnosisResult diagnose(DiagnosisRequest request, RunJournal journal) {
        int maxSteps = request.options().maxStepsOr(props.holmes().maxSteps());
        journal.begin(llm.model(), PROMPT_VERSION, new RunLimits(maxSteps, 0, props.holmes().timeout(), 0, 0, 0));
        String question = question(request.incident());
        journal.context(new HolmesContext(question, null, null, null));

        long startedAt = System.nanoTime();
        HolmesGateway.Report report = holmes.investigate(question, maxSteps);
        journal.totalSeconds((System.nanoTime() - startedAt) / 1e9);
        journal.usage(report.usage());
        journal.context(new HolmesContext(question, report.text(), report.finishReason(), null));

        Map<String, String> referenceTexts = new LinkedHashMap<>();
        StringBuilder index = new StringBuilder();
        for (HolmesGateway.Call call : report.calls()) {
            String id = "R" + (referenceTexts.size() + 1);
            journal.call(new ToolCall(id, null, call.tool(), Map.of("description", call.description()), call.ok(), null,
                    call.result().length(), clip(call.result(), MAX_STORED_RESULT_CHARS)));
            referenceTexts.put(id, call.description() + " " + call.result());
            index.append(id).append(": ").append(call.tool()).append(' ')
                    .append(clip(call.description(), MAX_INDEXED_DESCRIPTION_CHARS)).append('\n');
        }
        if (report.text().isBlank()) {
            return DiagnosisResult.failed(StopReason.NO_ANSWER, RunErrorCode.HOLMES_EMPTY_ANSWER, "HolmesGPT не дал ответа");
        }
        Answer answer = normalize(request, report, index.toString(), question, journal);
        boolean stepsExhausted = !report.calls().isEmpty() && report.usage().llmRequests() >= maxSteps;
        return DiagnosisResult.answered(stepsExhausted ? StopReason.MAX_STEPS : StopReason.FINAL_ANSWER, answer,
                ReferenceChecker.check(answer, referenceTexts));
    }

    private Answer normalize(DiagnosisRequest request, HolmesGateway.Report report, String index, String question, RunJournal journal) {
        LlmGateway.Reply reply = llm.structured(ChatMessages.singleRequest(NORMALIZER_PROMPT,
                "Tool calls made by the tool:\n" + (index.isBlank() ? "(none)\n" : index) + "\nReport:\n" + report.text()),
                AnswerSchema.NAME, AnswerSchema.ANSWER, props.oneShot().maxOutputTokens(), request.runId() + "-normalize");
        journal.context(new HolmesContext(question, report.text(), report.finishReason(),
                new HolmesContext.Normalizer(reply.usage().inputTokens(), reply.usage().outputTokens(), reply.seconds())));
        return parser.parse(reply.content());
    }

    /** Вопрос: те же алерты и окна, что у наших стратегий, и то же описание меток, что в инструментах нашего MCP-сервера. */
    static String question(Incident incident) {
        return """
                Incident in Kubernetes namespace otel-demo. Firing alerts:
                %s

                Investigate the window %s .. %s (UTC); do not use data after its end. The baseline to compare with is %s .. %s.
                Data layout: Loki streams have the labels service_name and k8s_namespace_name, severity is the metadata detected_level;
                Prometheus has span metrics traces_span_metrics_calls_total and traces_span_metrics_duration_milliseconds_bucket
                (labels service_name, span_name, span_kind, status_code) and the service graph traces_service_graph_request_total
                (client, server); container metrics are container_* (label container); Tempo traces have resource.service.name.
                Find the service where the problem originates and its cause, not where symptoms show up.
                Answer with up to 3 ranked hypotheses: service, cause, evidence, recommendations.""".formatted(
                incident.alerts().stream().map(DigestPrompt::alertLine).collect(Collectors.joining("\n")),
                incident.window().start(), incident.window().end(), incident.baseline().start(), incident.baseline().end());
    }

    private static String clip(String text, int maxChars) {
        return text.length() > maxChars ? text.substring(0, maxChars) : text;
    }
}
