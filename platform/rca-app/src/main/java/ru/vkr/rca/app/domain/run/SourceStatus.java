package ru.vkr.rca.app.domain.run;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Состояние источника при сборе данных: формат сервера телеметрии и снимка контекста в протоколе.
 *
 * @param error только у недоступного
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SourceStatus(boolean ok, String error, Integer signals, Double waitSeconds, Integer edges, Integer series, Integer lines) {

    public static SourceStatus unavailable(String error) {
        return new SourceStatus(false, error, null, null, null, null, null);
    }

    public static SourceStatus graph(int edges) {
        return new SourceStatus(true, null, null, null, edges, null, null);
    }

    public static SourceStatus rawSeries(int series) {
        return new SourceStatus(true, null, null, null, null, series, null);
    }

    public static SourceStatus rawLines(int lines) {
        return new SourceStatus(true, null, null, null, null, null, lines);
    }
}
