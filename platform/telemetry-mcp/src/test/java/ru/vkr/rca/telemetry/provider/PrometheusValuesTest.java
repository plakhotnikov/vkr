package ru.vkr.rca.telemetry.provider;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Prometheus отдаёт значения строками, включая «NaN» и «+Inf» (0/0, histogram_quantile без трафика). */
class PrometheusValuesTest {

    @Test
    void parsesNaNAndInfinityStrings() {
        var json = JsonMapper.builder().build();
        var v = json.readTree("[1797165000.1, \"NaN\", \"+Inf\", \"0.25\"]");
        assertThat(PrometheusMetricsProvider.num(v.get(1))).isNaN();
        assertThat(PrometheusMetricsProvider.num(v.get(2))).isInfinite();
        assertThat(PrometheusMetricsProvider.num(v.get(3))).isEqualTo(0.25);
        assertThat(PrometheusMetricsProvider.num(v.get(0))).isEqualTo(1797165000.1);
    }
}
