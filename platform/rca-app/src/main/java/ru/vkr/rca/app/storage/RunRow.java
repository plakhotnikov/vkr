package ru.vkr.rca.app.storage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

/** Строка таблицы run. */
record RunRow(String id, String incidentId, String strategy, String series, String model, String promptVersion, String limits,
        List<String> disabledSources, String topology, Instant startedAt, String stopReason, String error, String errorCode, long inputTokens,
        long cachedInputTokens, long outputTokens, int llmRequests, String timing, String context, List<String> missing) {

    static RunRow of(ResultSet row, int number) throws SQLException {
        return new RunRow(row.getString("id"), row.getString("incident_id"), row.getString("strategy"), row.getString("series"),
                row.getString("model"), row.getString("prompt_version"), row.getString("limits"), Columns.texts(row, "disabled_sources"),
                row.getString("topology"), Columns.time(row, "started_at"), row.getString("stop_reason"), row.getString("error"),
                row.getString("error_code"), row.getLong("input_tokens"), row.getLong("cached_input_tokens"), row.getLong("output_tokens"),
                row.getInt("llm_requests"), row.getString("timing"), row.getString("context"), Columns.texts(row, "missing"));
    }
}
