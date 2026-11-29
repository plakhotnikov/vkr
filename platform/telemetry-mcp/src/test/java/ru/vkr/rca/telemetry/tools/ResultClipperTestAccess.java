package ru.vkr.rca.telemetry.tools;

public final class ResultClipperTestAccess {
    public static String clip(String text, int limit) {
        return ResultClipper.clip(text, limit);
    }
}
