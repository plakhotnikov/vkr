package ru.vkr.rca.app.mcp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

/**
 * MCP-клиент к серверу телеметрии. Окно W передаётся в {@code _meta} каждого вызова:
 * модель его не видит и не может выйти за конец окна (правило ограждения, решение 28).
 */
@Component
public class TelemetryMcp {

    public static final String META_WINDOW_START = "vkr/windowStart";
    public static final String META_WINDOW_END = "vkr/windowEnd";
    public static final String META_BASELINE_START = "vkr/baselineStart";
    public static final String META_RAW = "vkr/raw";

    private final McpSyncClient client;

    public TelemetryMcp(List<McpSyncClient> clients) {
        if (clients.isEmpty()) {
            throw new IllegalStateException("нет подключения MCP (spring.ai.mcp.client.streamable-http.connections)");
        }
        this.client = clients.getFirst();
    }

    /** Инструменты сервера в формате function tools Chat Completions. */
    public List<Map<String, Object>> openAiTools() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (McpSchema.Tool t : client.listTools().tools()) {
            Map<String, Object> params = new LinkedHashMap<>(t.inputSchema() == null ? Map.of("type", "object") : t.inputSchema());
            params.remove("$schema");
            params.putIfAbsent("properties", Map.of());
            String desc = t.description() == null ? "" : t.description();
            out.add(Map.of("type", "function", "function",
                    Map.of("name", t.name(), "description", desc.length() > 1000 ? desc.substring(0, 1000) : desc,
                            "parameters", params)));
        }
        return out;
    }

    public record Result(String text, boolean error) {
    }

    public Result call(String name, Map<String, Object> args, Instant windowStart, Instant windowEnd) {
        return call(name, args, Map.of(META_WINDOW_START, windowStart.toString(), META_WINDOW_END, windowEnd.toString()));
    }

    /**
     * Вызов от самой платформы (сбор данных однократных стратегий): окна W и B в {@code _meta},
     * результат без обрезки ({@code vkr/raw}). Модель такой вызов сделать не может — _meta задаёт платформа.
     */
    public Result callRaw(String name, Map<String, Object> args, Instant windowStart, Instant windowEnd, Instant baselineStart) {
        return call(name, args, Map.of(META_WINDOW_START, windowStart.toString(), META_WINDOW_END, windowEnd.toString(),
                META_BASELINE_START, baselineStart.toString(), META_RAW, "true"));
    }

    private Result call(String name, Map<String, Object> args, Map<String, Object> meta) {
        McpSchema.CallToolResult r = client.callTool(new McpSchema.CallToolRequest(name, args, meta));
        StringBuilder sb = new StringBuilder();
        for (McpSchema.Content c : r.content()) {
            if (c instanceof McpSchema.TextContent tc) {
                sb.append(tc.text());
            }
        }
        boolean error = Boolean.TRUE.equals(r.isError()) || sb.indexOf("{\"error\":") == 0;
        return new Result(sb.toString(), error);
    }
}
