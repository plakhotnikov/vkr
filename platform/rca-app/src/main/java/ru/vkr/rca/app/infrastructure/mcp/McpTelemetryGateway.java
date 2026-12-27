package ru.vkr.rca.app.infrastructure.mcp;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.diagnosis.port.TelemetryGateway;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunConditions;
import ru.vkr.rca.app.domain.run.TelemetrySource;

/**
 * MCP-клиент к серверу телеметрии. Окна и условия запуска передаются в {@code _meta} каждого вызова:
 * модель их не видит и не может выйти за конец окна (правило ограждения, решение 28).
 */
@Component
class McpTelemetryGateway implements TelemetryGateway {

    private static final String META_WINDOW_START = "vkr/windowStart";
    private static final String META_WINDOW_END = "vkr/windowEnd";
    private static final String META_BASELINE_START = "vkr/baselineStart";
    private static final String META_DISABLED_SOURCES = "vkr/disabledSources";
    private static final String META_TOPOLOGY = "vkr/topology";
    /** Результат без обрезки. Модель такой вызов сделать не может: _meta задаёт платформа. */
    private static final String META_RAW = "vkr/raw";

    /** Так сервер телеметрии сообщает об отказе источника. */
    private static final String ERROR_PREFIX = "{\"error\":";
    private static final int MAX_DESCRIPTION_CHARS = 1000;

    /** Алерт в формате инструмента {@code list_alerts}. */
    private record AlertJson(String name, Map<String, String> labels, String severity, Instant startsAt, String status,
            Map<String, String> annotations) {

        Alert toDomain() {
            return new Alert(name, labels == null ? Map.of() : labels, severity, startsAt, status, annotations);
        }
    }

    private final McpSyncClient client;
    private final JsonMapper json;

    McpTelemetryGateway(List<McpSyncClient> clients, JsonMapper json) {
        if (clients.isEmpty()) {
            throw new IllegalStateException("нет подключения MCP (spring.ai.mcp.client.streamable-http.connections)");
        }
        this.client = clients.getFirst();
        this.json = json;
    }

    @Override
    public List<Map<String, Object>> toolDefinitions() {
        return client.listTools().tools().stream().map(McpTelemetryGateway::definition).toList();
    }

    private static Map<String, Object> definition(McpSchema.Tool tool) {
        Map<String, Object> parameters = new LinkedHashMap<>(tool.inputSchema() == null ? Map.of("type", "object") : tool.inputSchema());
        parameters.remove("$schema");
        parameters.putIfAbsent("properties", Map.of());
        String description = tool.description() == null ? "" : tool.description();
        return Map.of("type", "function", "function", Map.of("name", tool.name(),
                "description", description.substring(0, Math.min(MAX_DESCRIPTION_CHARS, description.length())), "parameters", parameters));
    }

    @Override
    public ToolResult call(String tool, Map<String, Object> args, Incident incident, RunConditions conditions) {
        return call(tool, args, meta(incident, conditions));
    }

    @Override
    public ToolResult callUnclipped(String tool, Map<String, Object> args, Incident incident, RunConditions conditions) {
        Map<String, Object> meta = meta(incident, conditions);
        meta.put(META_RAW, "true");
        return call(tool, args, meta);
    }

    @Override
    public List<Alert> firingAlerts() {
        ToolResult result = call("list_alerts", Map.of(), Map.of());
        if (result.error()) {
            throw new IllegalStateException("list_alerts вернул ошибку");
        }
        List<AlertJson> alerts = json.readValue(result.text(), new TypeReference<>() {
        });
        return alerts.stream().map(AlertJson::toDomain).filter(Alert::firing).toList();
    }

    private static Map<String, Object> meta(Incident incident, RunConditions conditions) {
        Map<String, Object> meta = new LinkedHashMap<>();
        if (!conditions.disabledSources().isEmpty()) {
            meta.put(META_DISABLED_SOURCES, conditions.disabledSources().stream().map(TelemetrySource::code).collect(Collectors.joining(",")));
        }
        if (conditions.topology() != null) {
            meta.put(META_TOPOLOGY, conditions.topology().code());
        }
        meta.put(META_WINDOW_START, incident.window().start().toString());
        meta.put(META_WINDOW_END, incident.window().end().toString());
        meta.put(META_BASELINE_START, incident.baseline().start().toString());
        return meta;
    }

    private ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(tool, args, meta));
        String text = result.content().stream().filter(McpSchema.TextContent.class::isInstance).map(McpSchema.TextContent.class::cast)
                .map(McpSchema.TextContent::text).collect(Collectors.joining());
        return new ToolResult(text, Boolean.TRUE.equals(result.isError()) || text.startsWith(ERROR_PREFIX));
    }
}
