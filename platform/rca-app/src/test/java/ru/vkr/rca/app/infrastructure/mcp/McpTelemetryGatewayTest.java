package ru.vkr.rca.app.infrastructure.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.diagnosis.port.TelemetryGateway.ToolResult;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunConditions;
import ru.vkr.rca.app.domain.run.TelemetrySource;
import ru.vkr.rca.app.domain.run.TopologySource;

class McpTelemetryGatewayTest {

    private final McpSyncClient client = mock(McpSyncClient.class);
    private final McpTelemetryGateway gateway = new McpTelemetryGateway(List.of(client), JsonMapper.builder().build());
    private final Incident incident = TestData.incident("i1");

    private void answer(String text) {
        when(client.callTool(any())).thenReturn(McpSchema.CallToolResult.builder().addTextContent(text).isError(false).build());
    }

    private McpSchema.CallToolRequest sent() {
        ArgumentCaptor<McpSchema.CallToolRequest> request = ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
        verify(client).callTool(request.capture());
        return request.getValue();
    }

    @Test
    void windowsAndConditionsTravelInMeta() {
        answer("{}");
        RunConditions conditions = new RunConditions(List.of(TelemetrySource.TRACES, TelemetrySource.LOGS), TopologySource.STATIC);
        gateway.callUnclipped("get_signals", Map.of("a", 1), incident, conditions);
        assertThat(sent().arguments()).isEqualTo(Map.of("a", 1));
        assertThat(sent().meta()).isEqualTo(Map.of("vkr/disabledSources", "logs,traces", "vkr/topology", "static", "vkr/raw", "true",
                "vkr/windowStart", "2026-12-26T11:45:00Z", "vkr/windowEnd", "2026-12-26T12:02:00Z", "vkr/baselineStart", "2026-12-26T10:45:00Z"));
    }

    @Test
    void sourceFailureIsAnError() {
        answer("{\"error\":\"source 'logs' is unavailable\"}");
        ToolResult result = gateway.call("query_logs", Map.of(), incident, RunConditions.NONE);
        assertThat(result.error()).isTrue();
        assertThat(sent().meta()).doesNotContainKeys("vkr/raw", "vkr/disabledSources", "vkr/topology");
    }

    @Test
    void onlyFiringAlertsAreTaken() {
        answer("""
                [{"name":"A","labels":{"service_name":"cart"},"severity":"critical","startsAt":"2026-12-26T12:00:00Z","status":"firing"},
                 {"name":"B","labels":{},"startsAt":"2026-12-26T12:00:00Z","status":"resolved","annotations":{}}]""");
        assertThat(gateway.firingAlerts()).extracting(Alert::name).containsExactly("A");
    }
}
