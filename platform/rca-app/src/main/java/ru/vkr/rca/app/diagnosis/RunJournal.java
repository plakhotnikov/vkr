package ru.vkr.rca.app.diagnosis;

import java.util.ArrayList;
import java.util.List;

import ru.vkr.rca.app.domain.run.RunContext;
import ru.vkr.rca.app.domain.run.RunLimits;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.RunTiming;
import ru.vkr.rca.app.domain.run.TokenUsage;
import ru.vkr.rca.app.domain.run.ToolCall;

/**
 * Журнал одного запуска: стратегия дописывает ход, платформа сохраняет его и после сбоя. Менять записанное
 * нельзя — только добавлять; исключение — снимок контекста, он заменяется более полным. Не потокобезопасен:
 * запуск идёт в одном потоке.
 */
public final class RunJournal {

    private String model;
    private String promptVersion;
    private RunLimits limits;
    private RunContext context;
    private TokenUsage usage = TokenUsage.ZERO;
    private double llmSeconds;
    private double toolsSeconds;
    private Double measuredTotalSeconds;
    private final List<RunStep> steps = new ArrayList<>();
    private final List<ToolCall> calls = new ArrayList<>();

    /** @param model null и {@code promptVersion} null — стратегия без LLM */
    public void begin(String model, String promptVersion, RunLimits limits) {
        this.model = model;
        this.promptVersion = promptVersion;
        this.limits = limits;
    }

    public void context(RunContext snapshot) {
        this.context = snapshot;
    }

    public void step(RunStep step) {
        steps.add(step);
    }

    public void call(ToolCall call) {
        calls.add(call);
    }

    public void usage(TokenUsage spent) {
        usage = usage.plus(spent);
    }

    public void llmSeconds(double seconds) {
        llmSeconds = roundToHundredths(llmSeconds + seconds);
    }

    public void toolsSeconds(double seconds) {
        toolsSeconds = roundToHundredths(toolsSeconds + seconds);
    }

    /** Стратегия измерила общее время сама (S6: без перевода ответа). */
    public void totalSeconds(double seconds) {
        measuredTotalSeconds = roundToHundredths(seconds);
    }

    /** @param elapsedSeconds время запуска по часам платформы — если стратегия не измерила своё */
    public RunTiming timing(double elapsedSeconds) {
        return new RunTiming(llmSeconds, toolsSeconds,
                measuredTotalSeconds == null ? roundToHundredths(elapsedSeconds) : measuredTotalSeconds);
    }

    public String model() {
        return model;
    }

    public String promptVersion() {
        return promptVersion;
    }

    public RunLimits limits() {
        return limits;
    }

    public RunContext context() {
        return context;
    }

    public TokenUsage usage() {
        return usage;
    }

    public List<RunStep> steps() {
        return List.copyOf(steps);
    }

    public List<ToolCall> calls() {
        return List.copyOf(calls);
    }

    private static double roundToHundredths(double seconds) {
        return Math.round(seconds * 100) / 100.0;
    }
}
