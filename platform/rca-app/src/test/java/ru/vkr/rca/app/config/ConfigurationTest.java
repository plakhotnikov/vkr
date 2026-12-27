package ru.vkr.rca.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import ru.vkr.rca.app.TestData;

/** Неверная настройка — отказ при старте, а не посреди серии экспериментов. */
class ConfigurationTest {

    @Configuration
    @EnableConfigurationProperties(RcaProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner application = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer()).withUserConfiguration(Config.class);

    @Test
    void shippedConfigurationIsValid() {
        application.run(context -> assertThat(context.getBean(RcaProperties.class).limits().maxSteps()).isEqualTo(12));
    }

    @ParameterizedTest
    @ValueSource(strings = {"limits.max-steps=0", "one-shot.gamma=1.5", "one-shot.top-k=0", "llm.base-url=localhost", "llm.timeout=0s", "before=0s",
            "background.parallelism=0", "holmes.command=", "naive.metrics-share=2"})
    void wrongValueStopsTheStart(String property) {
        application.withPropertyValues("vkr.rca." + property).run(context -> assertThat(context).hasFailed());
    }

    @Test
    void keyIsNotPrinted() {
        assertThat(TestData.props().toString()).doesNotContain("secret-key");
    }
}
