package ru.vkr.rca.app.storage;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Значения колонок PostgreSQL: jsonb, массивы, время. NUL в тексте PostgreSQL не хранит, а в строках логов он бывает — вырезаем. */
@Component
class Columns {

    /** Экранированный \\u0000 в JSON; чётные обратные косые перед ним — обычный текст. */
    private static final Pattern ESCAPED_NUL = Pattern.compile("(?<!\\\\)((?:\\\\\\\\)*)\\\\u0000");

    private final JsonMapper json;

    Columns(JsonMapper json) {
        this.json = json;
    }

    String toJson(Object value) {
        return value == null ? null : ESCAPED_NUL.matcher(json.writeValueAsString(value)).replaceAll("$1");
    }

    <T> T fromJson(String value, Class<T> type) {
        return value == null ? null : json.readValue(value, type);
    }

    <T> T fromJson(String value, TypeReference<T> type) {
        return value == null ? null : json.readValue(value, type);
    }

    static String text(String value) {
        return value == null ? null : value.replace("\u0000", "");
    }

    static String[] texts(Collection<String> values) {
        return values == null ? null : values.stream().map(Columns::text).toArray(String[]::new);
    }

    static List<String> texts(ResultSet row, String column) throws SQLException {
        Array array = row.getArray(column);
        return array == null ? null : List.of((String[]) array.getArray());
    }

    static OffsetDateTime time(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    static Instant time(ResultSet row, String column) throws SQLException {
        Timestamp timestamp = row.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
