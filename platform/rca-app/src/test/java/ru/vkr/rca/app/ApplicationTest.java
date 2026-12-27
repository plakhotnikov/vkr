package ru.vkr.rca.app;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import ru.vkr.rca.app.diagnosis.port.HolmesGateway;
import ru.vkr.rca.app.diagnosis.port.LlmGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.domain.run.TokenUsage;

/** Приложение целиком на настоящем PostgreSQL; LLM, телеметрия и HolmesGPT подменены. Без Docker пропускается. */
@SpringBootTest(properties = {"spring.ai.mcp.client.enabled=false", "vkr.rca.scenarios-dir=../../scenarios"})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
public abstract class ApplicationTest {

    protected static final String ANSWER = """
            {"hypotheses":[{"service":"payment","cause_group":"code_error","subtype":"x","explanation":"y","evidence":["S1"],
            "recommendations":[{"kind":"check","action":"logs","evidence":["R9"]}]}],"missing":["traces"]}""";

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JdbcClient db;
    @MockitoBean
    protected LlmGateway llm;
    @MockitoBean
    protected TelemetryGateway telemetry;
    @MockitoBean
    protected HolmesGateway holmes;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgreSQLContainer postgres = PostgresContainer.started();
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @BeforeEach
    void cleanDatabaseAndStubs() {
        db.sql("truncate incident, webhook_event restart identity cascade").update();
        when(llm.model()).thenReturn("m");
        when(llm.structured(any(), any(), any(), anyInt(), any())).thenReturn(reply(ANSWER));
        when(telemetry.callUnclipped(eq("get_signals"), any(), any(), any())).thenReturn(fixture("signals"));
        when(telemetry.callUnclipped(eq("service_graph"), any(), any(), any())).thenReturn(fixture("graph"));
    }

    protected static LlmGateway.Reply reply(String content) {
        return new LlmGateway.Reply(Map.of("role", "assistant", "content", content), content, List.of(), new TokenUsage(100, 0, 10, 1), "stop", 0.1);
    }

    private static ToolResult fixture(String name) {
        return new ToolResult(TestData.resource("fixtures/" + name + ".json"), false);
    }

    protected long count(String table) {
        return db.sql("select count(*) from " + table).query(Long.class).single();
    }
}
