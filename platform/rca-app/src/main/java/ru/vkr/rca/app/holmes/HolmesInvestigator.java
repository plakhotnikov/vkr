package ru.vkr.rca.app.holmes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.agent.AnswerSchema;
import ru.vkr.rca.app.agent.RefChecker;
import ru.vkr.rca.app.agent.RunProtocol;
import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.incident.Alert;
import ru.vkr.rca.app.incident.Incident;
import ru.vkr.rca.app.llm.LlmClient;
import ru.vkr.rca.app.run.DiagnosisStrategy;
import ru.vkr.rca.app.run.RunOptions;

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

    public static final String PROMPT_VERSION = "holmes-h-v1";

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
            """.formatted(String.join(", ", AnswerSchema.CAUSE_GROUPS));

    private final LlmClient llm;
    private final RcaProperties props;
    private final JsonMapper json = JsonMapper.builder().build();

    public HolmesInvestigator(LlmClient llm, RcaProperties props) {
        this.llm = llm;
        this.props = props;
    }

    @Override
    public Set<String> ids() {
        return Set.of("S6");
    }

    @Override
    public void diagnose(Incident incident, String id, RunOptions options, RunProtocol p) {
        if (!options.conditions().isDefault()) {
            throw new IllegalArgumentException("условия запуска (источники, граф) для S6 не поддержаны: у HolmesGPT свои подключения");
        }
        RcaProperties.Holmes cfg = props.holmes();
        int steps = options.maxSteps() == null ? cfg.maxSteps() : options.maxSteps();
        p.model = llm.model();
        p.promptVersion = PROMPT_VERSION;
        p.limits = new RcaProperties.Limits(steps, 0, cfg.timeout(), 0, 0, 0);
        String question = question(incident);
        p.context = new LinkedHashMap<>(Map.of("prompt", question));

        long t0 = System.nanoTime();
        JsonNode out = execute(cfg, steps, question);
        double seconds = Math.round((System.nanoTime() - t0) / 1e7) / 100.0;
        p.timing.put("total_seconds", seconds);
        p.addUsage(out.path("prompt_tokens").asLong(0), out.path("cached_tokens").asLong(0), out.path("completion_tokens").asLong(0));
        p.usage.put("llm_requests", out.path("num_llm_calls").asInt(0));
        String report = out.path("result").asString("");
        p.context.put("report", report);
        p.context.put("finish_reason", out.path("finish_reason").asString(""));

        Map<String, String> refTexts = new LinkedHashMap<>();
        StringBuilder index = new StringBuilder();
        int n = 0;
        for (JsonNode c : out.path("tool_calls")) {
            String ref = "R" + ++n;
            JsonNode res = c.path("result");
            String data = res.path("data").isString() ? res.path("data").asString() : String.valueOf(res.path("data"));
            String what = c.path("description").asString(c.path("tool_name").asString(""));
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("id", ref);
            call.put("tool", c.path("tool_name").asString("?"));
            call.put("args", Map.of("description", what));
            call.put("ok", !"error".equals(res.path("status").asString("")));
            call.put("chars", data.length());
            call.put("result", data.length() > 6000 ? data.substring(0, 6000) : data);
            p.calls.add(call);
            refTexts.put(ref, what + " " + data);
            index.append(ref).append(": ").append(c.path("tool_name").asString("?")).append(' ')
                    .append(what.length() > 300 ? what.substring(0, 300) : what).append('\n');
        }
        if (report.isBlank()) {
            p.stopReason = "no_answer";
            p.error = "HolmesGPT не дал ответа";
            return;
        }
        normalize(report, index.toString(), refTexts, p);
        p.stopReason = n > 0 && p.usage.get("llm_requests").intValue() >= steps ? "max_steps" : "final_answer";
    }

    private void normalize(String report, String index, Map<String, String> refTexts, RunProtocol p) {
        LlmClient.Reply r = llm.structured(List.of(Map.of("role", "system", "content", NORMALIZER_PROMPT),
                Map.of("role", "user", "content", "Tool calls made by the tool:\n" + (index.isBlank() ? "(none)\n" : index) + "\nReport:\n" + report)),
                "rca_answer", AnswerSchema.ANSWER, props.oneShot().maxOutputTokens(), p.runId + "-normalize");
        p.context.put("normalizer", Map.of("input_tokens", r.inputTokens(), "output_tokens", r.outputTokens(), "seconds", r.seconds()));
        try {
            p.answer = json.readValue(r.content(), new TypeReference<Map<String, Object>>() {
            });
        } catch (RuntimeException e) {
            throw new IllegalStateException("перевод ответа HolmesGPT в H: " + e.getMessage(), e);
        }
        p.refCheck = RefChecker.check(p.answer, refTexts);
    }

    /** Вопрос: те же алерты и окна, что у наших стратегий, и то же описание меток, что в инструментах нашего MCP-сервера. */
    static String question(Incident inc) {
        String alerts = inc.alerts().stream().map(HolmesInvestigator::describe).collect(Collectors.joining("\n"));
        return """
                Incident in Kubernetes namespace otel-demo. Firing alerts:
                %s

                Investigate the window %s .. %s (UTC); do not use data after its end. The baseline to compare with is %s .. %s.
                Data layout: Loki streams have the labels service_name and k8s_namespace_name, severity is the metadata detected_level;
                Prometheus has span metrics traces_span_metrics_calls_total and traces_span_metrics_duration_milliseconds_bucket
                (labels service_name, span_name, span_kind, status_code) and the service graph traces_service_graph_request_total
                (client, server); container metrics are container_* (label container); Tempo traces have resource.service.name.
                Find the service where the problem originates and its cause, not where symptoms show up.
                Answer with up to 3 ranked hypotheses: service, cause, evidence, recommendations.""".formatted(alerts,
                inc.window().start(), inc.window().end(), inc.baseline().start(), inc.baseline().end());
    }

    private static String describe(Alert a) {
        Map<String, String> labels = new LinkedHashMap<>(a.labels());
        labels.remove("alertname");
        labels.remove("severity");
        String summary = a.annotations() == null ? "" : a.annotations().getOrDefault("summary", "");
        return "- %s severity=%s labels=%s started=%s %s".formatted(a.name(), a.severity(), labels, a.startsAt(), summary);
    }

    private JsonNode execute(RcaProperties.Holmes cfg, int steps, String question) {
        try {
            Path out = Files.createTempFile("holmes-", ".json"), logFile = Files.createTempFile("holmes-", ".log");
            try {
                List<String> cmd = new ArrayList<>(List.of(Path.of(cfg.command()).toAbsolutePath().normalize().toString(),
                        String.valueOf(steps), question));
                ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(logFile.toFile());
                pb.environment().put("HOLMES_OUT", out.toString());
                Process proc = pb.start();
                proc.getOutputStream().close();
                Duration timeout = cfg.timeout();
                if (!proc.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
                    proc.descendants().forEach(ProcessHandle::destroyForcibly);
                    proc.destroyForcibly();
                    throw new IllegalStateException("HolmesGPT не уложился в " + timeout);
                }
                if (proc.exitValue() != 0 || Files.size(out) == 0) {
                    String text = Files.readString(logFile);
                    throw new IllegalStateException("HolmesGPT: код " + proc.exitValue() + ": "
                            + text.substring(Math.max(0, text.length() - 800)));
                }
                return json.readTree(Files.readString(out));
            } finally {
                Files.deleteIfExists(out);
                Files.deleteIfExists(logFile);
            }
        } catch (IOException e) {
            throw new IllegalStateException("запуск HolmesGPT: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("запуск HolmesGPT прерван", e);
        }
    }
}
