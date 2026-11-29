package ru.vkr.rca.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Веб-приложение (контейнер C4): приём алертов, стратегии, лимиты, MCP-клиент, вызовы LLM. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class RcaApplication {

    public static void main(String[] args) {
        SpringApplication.run(RcaApplication.class, args);
    }
}
