package ru.vkr.rca.app.diagnosis;

import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.run.RunConditions;
import ru.vkr.rca.app.domain.run.RunOptions;

/** @param runId метка запросов к LLM: по ней прокси разносит затраты */
public record DiagnosisRequest(String runId, String strategy, Incident incident, RunOptions options) {

    public RunConditions conditions() {
        return options.conditions();
    }
}
