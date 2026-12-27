package ru.vkr.rca.app.domain.run;

/** Фильтр сводки. null — не ограничивает. */
public record RunFilter(String incident, String scenario, String strategy, String series) {

    public static RunFilter ofIncident(String incident) {
        return new RunFilter(incident, null, null, null);
    }
}
