package ru.vkr.rca.app.storage;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonValue;

import ru.vkr.rca.app.domain.run.RunContext;

/** Снимок контекста, прочитанный из базы: отдаётся как есть, состав полей зависит от версии, которая его записала. */
record StoredContext(@JsonValue Map<String, Object> fields) implements RunContext {
}
