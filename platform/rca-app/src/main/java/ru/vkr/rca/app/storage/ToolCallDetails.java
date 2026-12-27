package ru.vkr.rca.app.storage;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Колонка tool_call.details. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record ToolCallDetails(Integer chars) {
}
