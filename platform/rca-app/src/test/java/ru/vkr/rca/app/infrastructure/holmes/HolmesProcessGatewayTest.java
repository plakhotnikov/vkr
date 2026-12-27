package ru.vkr.rca.app.infrastructure.holmes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.port.HolmesGateway;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.TokenUsage;

@ExtendWith(OutputCaptureExtension.class)
class HolmesProcessGatewayTest {

    @TempDir
    Path dir;

    private HolmesProcessGateway gateway(String script) throws IOException {
        Path file = Files.writeString(dir.resolve("ask.sh"), "#!/bin/sh\n" + script);
        assertThat(file.toFile().setExecutable(true)).isTrue();
        return new HolmesProcessGateway(TestData.props("http://localhost:1", file.toString()), JsonMapper.builder().build());
    }

    @Test
    void readsReport() throws IOException {
        HolmesGateway.Report report = gateway("""
                echo "{\\"result\\":\\"$1 $2\\",\\"prompt_tokens\\":500,\\"completion_tokens\\":20,\\"num_llm_calls\\":3,
                \\"tool_calls\\":[{\\"tool_name\\":\\"logs\\",\\"description\\":\\"payment logs\\",\\"result\\":{\\"status\\":\\"error\\",\\"data\\":\\"x\\"}}]}" > "$HOLMES_OUT"
                """).investigate("вопрос", 7);
        assertThat(report.text()).isEqualTo("7 вопрос");
        assertThat(report.usage()).isEqualTo(new TokenUsage(500, 0, 20, 3));
        assertThat(report.calls()).containsExactly(new HolmesGateway.Call("logs", "payment logs", false, "x"));
    }

    @Test
    void consoleOutputOfAFailedAgentIsNotPublished(CapturedOutput output) throws IOException {
        HolmesProcessGateway gateway = gateway("echo 'OPENAI_API_KEY=secret'; exit 3");
        assertThatThrownBy(() -> gateway.investigate("q", 1)).isInstanceOf(DiagnosisException.class).hasMessage("HolmesGPT завершился с кодом 3");
        assertThat(output).doesNotContain("secret");
    }

    @Test
    void missingAgentIsAFailedRun() {
        HolmesProcessGateway gateway = new HolmesProcessGateway(TestData.props("http://localhost:1", dir.resolve("no.sh").toString()),
                JsonMapper.builder().build());
        assertThatThrownBy(() -> gateway.investigate("q", 1)).isInstanceOfSatisfying(DiagnosisException.class,
                e -> assertThat(e.code()).isEqualTo(RunErrorCode.HOLMES_FAILED));
    }

    /** Срок вышел: ни агент, ни его потомки не должны продолжать работу. */
    @Test
    void timedOutAgentIsKilledWithItsChildren() throws IOException {
        Path pid = dir.resolve("pid");
        HolmesProcessGateway gateway = gateway("sleep 60 &\necho $! > " + pid + "\nwait\n");
        assertThatThrownBy(() -> gateway.investigate("q", 1)).isInstanceOfSatisfying(DiagnosisException.class,
                e -> assertThat(e.code()).isEqualTo(RunErrorCode.HOLMES_TIMEOUT));
        long child = Long.parseLong(Files.readString(pid).strip());
        Awaitility.await().atMost(Duration.ofSeconds(3)).pollInterval(50, TimeUnit.MILLISECONDS)
                .until(() -> ProcessHandle.of(child).map(p -> !p.isAlive()).orElse(true));
    }
}
