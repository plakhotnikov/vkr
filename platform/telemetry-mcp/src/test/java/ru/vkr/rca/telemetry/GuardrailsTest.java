package ru.vkr.rca.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import ru.vkr.rca.telemetry.model.TimeRange;
import ru.vkr.rca.telemetry.provider.K8sProviderTestAccess;
import ru.vkr.rca.telemetry.tools.ResultClipperTestAccess;

class GuardrailsTest {

    static final Instant END = Instant.parse("2026-11-20T12:00:00Z");

    @Test
    void relativeTimeIsCountedFromWindowEnd() {
        TimeRange r = TimeRange.resolve("-15m", null, END.toString(), Duration.ofMinutes(30));
        assertThat(r.start()).isEqualTo(END.minus(Duration.ofMinutes(15)));
        assertThat(r.end()).isEqualTo(END);
    }

    @Test
    void queryNeverLooksPastWindowEnd() {
        TimeRange r = TimeRange.resolve(END.minusSeconds(60).toString(), END.plusSeconds(3600).toString(), END.toString(),
                Duration.ofMinutes(30));
        assertThat(r.end()).isEqualTo(END);
        TimeRange future = TimeRange.resolve(END.plusSeconds(600).toString(), null, END.toString(), Duration.ofMinutes(30));
        assertThat(future.start()).isBefore(future.end());
        assertThat(future.end()).isEqualTo(END);
    }

    @Test
    void unixSecondsAndDefaultsAreAccepted() {
        TimeRange r = TimeRange.resolve(String.valueOf(END.getEpochSecond() - 120), null, END.toString(), Duration.ofMinutes(30));
        assertThat(r.length()).isEqualTo(Duration.ofMinutes(2));
        TimeRange d = TimeRange.resolve(null, null, END.toString(), Duration.ofMinutes(30));
        assertThat(d.length()).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void hugeResultIsTruncatedWithHint() {
        String out = ResultClipperTestAccess.clip("x".repeat(100), 20);
        assertThat(out).startsWith("x".repeat(20)).contains("TRUNCATED").contains("Narrow the query");
        assertThat(ResultClipperTestAccess.clip("short", 20)).isEqualTo("short");
    }

    @Test
    void deletedPodNameMapsToService() {
        assertThat(K8sProviderTestAccess.guess("payment-767f6464f-2zczj")).isEqualTo("payment");
        assertThat(K8sProviderTestAccess.guess("product-catalog-6cf6f5665-5t9hs")).isEqualTo("product-catalog");
    }
}
