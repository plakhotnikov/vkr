package ru.vkr.rca.app.agent;

import java.util.List;

public final class AgentTestAccess {
    public static boolean stalled(List<String> tops, List<Boolean> evidence, int k) {
        return StepwiseInvestigator.stalled(tops, evidence, k);
    }

    public static boolean looksEmpty(String text) {
        return StepwiseInvestigator.looksEmpty(text);
    }
}
