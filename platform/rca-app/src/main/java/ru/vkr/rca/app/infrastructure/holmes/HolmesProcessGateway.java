package ru.vkr.rca.app.infrastructure.holmes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.port.HolmesGateway;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.TokenUsage;

/** HolmesGPT отдельным процессом (stand/holmes/ask.sh): вопрос — аргументом, отчёт — JSON в файле {@code HOLMES_OUT}. */
@Component
class HolmesProcessGateway implements HolmesGateway {

    private static final Logger log = LoggerFactory.getLogger(HolmesProcessGateway.class);

    private final RcaProperties.Holmes settings;
    private final JsonMapper json;

    HolmesProcessGateway(RcaProperties props, JsonMapper json) {
        this.settings = props.holmes();
        this.json = json;
    }

    @Override
    public Report investigate(String question, int maxSteps) {
        try {
            Path output = Files.createTempFile("holmes-", ".json");
            Path console = Files.createTempFile("holmes-", ".log");
            try {
                run(question, maxSteps, output, console);
                return report(json.readTree(Files.readString(output)));
            } finally {
                Files.deleteIfExists(output);
                Files.deleteIfExists(console);
            }
        } catch (IOException e) {
            throw new DiagnosisException(RunErrorCode.HOLMES_FAILED, "HolmesGPT не запустился", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DiagnosisException(RunErrorCode.HOLMES_FAILED, "запуск HolmesGPT прерван", e);
        }
    }

    private void run(String question, int maxSteps, Path output, Path console) throws IOException, InterruptedException {
        String command = Path.of(settings.command()).toAbsolutePath().normalize().toString();
        ProcessBuilder builder = new ProcessBuilder(command, String.valueOf(maxSteps), question)
                .redirectErrorStream(true).redirectOutput(console.toFile());
        builder.environment().put("HOLMES_OUT", output.toString());
        Process process = builder.start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(settings.timeout().toSeconds(), TimeUnit.SECONDS)) {
                throw new DiagnosisException(RunErrorCode.HOLMES_TIMEOUT, "HolmesGPT не уложился в " + settings.timeout());
            }
            if (process.exitValue() != 0 || Files.size(output) == 0) {
                // Вывод агента содержит телеметрию и, возможно, ключи: в журнал и протокол не пишем.
                log.warn("HolmesGPT: код {}, вывод {} байт; повторите вручную: stand/holmes/ask.sh", process.exitValue(), Files.size(console));
                throw new DiagnosisException(RunErrorCode.HOLMES_FAILED, "HolmesGPT завершился с кодом " + process.exitValue());
            }
        } finally {
            // Срок вышел или платформу останавливают: агент не должен остаться работать сам по себе.
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    private static Report report(JsonNode output) {
        List<Call> calls = new ArrayList<>();
        for (JsonNode call : output.path("tool_calls")) {
            JsonNode result = call.path("result");
            JsonNode data = result.path("data");
            String tool = call.path("tool_name").asString("?");
            calls.add(new Call(tool, call.path("description").asString(call.path("tool_name").asString("")),
                    !"error".equals(result.path("status").asString("")), data.isString() ? data.asString() : data.toString()));
        }
        return new Report(output.path("result").asString(""), output.path("finish_reason").asString(""),
                new TokenUsage(output.path("prompt_tokens").asLong(0), output.path("cached_tokens").asLong(0),
                        output.path("completion_tokens").asLong(0), output.path("num_llm_calls").asInt(0)),
                calls);
    }
}
