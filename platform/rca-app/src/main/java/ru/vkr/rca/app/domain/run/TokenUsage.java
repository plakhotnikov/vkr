package ru.vkr.rca.app.domain.run;

/** Фактический расход из {@code usage} провайдера. */
public record TokenUsage(long inputTokens, long cachedInputTokens, long outputTokens, int llmRequests) {

    public static final TokenUsage ZERO = new TokenUsage(0, 0, 0, 0);

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(inputTokens + other.inputTokens, cachedInputTokens + other.cachedInputTokens,
                outputTokens + other.outputTokens, llmRequests + other.llmRequests);
    }
}
