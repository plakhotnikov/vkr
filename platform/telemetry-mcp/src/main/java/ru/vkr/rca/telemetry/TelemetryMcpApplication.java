package ru.vkr.rca.telemetry;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** MCP-сервер телеметрии: инструменты, провайдеры, нормализация (контейнер C4 «MCP-сервер»). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class TelemetryMcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(TelemetryMcpApplication.class, args);
    }
}
