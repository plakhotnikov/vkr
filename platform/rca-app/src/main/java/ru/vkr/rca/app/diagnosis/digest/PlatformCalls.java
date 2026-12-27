package ru.vkr.rca.app.diagnosis.digest;

import java.util.Map;

import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.diagnosis.DiagnosisRequest;
import ru.vkr.rca.app.diagnosis.RunJournal;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.ToolCall;

/** Вызовы, которыми платформа сама собирает данные: номера D1, D2, … и время — в журнал, в том числе у неудачных. */
public final class PlatformCalls {

    private final TelemetryGateway telemetry;
    private final DiagnosisRequest request;
    private final RunJournal journal;

    public PlatformCalls(TelemetryGateway telemetry, DiagnosisRequest request, RunJournal journal) {
        this.telemetry = telemetry;
        this.request = request;
        this.journal = journal;
    }

    /**
     * @return ответ инструмента, в том числе отказ источника
     * @throws DiagnosisException сервер телеметрии не ответил
     */
    public ToolResult call(String tool, Map<String, Object> args) {
        long startedAt = System.nanoTime();
        try {
            ToolResult result = telemetry.callUnclipped(tool, args, request.incident(), request.conditions());
            record(tool, args, !result.error(), startedAt, result.text().length());
            return result;
        } catch (RuntimeException e) {
            record(tool, args, false, startedAt, null);
            throw new DiagnosisException(RunErrorCode.TELEMETRY_FAILED, tool + ": сервер телеметрии не ответил", e);
        }
    }

    private void record(String tool, Map<String, Object> args, boolean ok, long startedAt, Integer chars) {
        double seconds = Math.round((System.nanoTime() - startedAt) / 1e6) / 1000.0;
        journal.call(new ToolCall("D" + (journal.calls().size() + 1), null, tool, args, ok, seconds, chars, null));
    }
}
