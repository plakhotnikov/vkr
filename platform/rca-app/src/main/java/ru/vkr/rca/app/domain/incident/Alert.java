package ru.vkr.rca.app.domain.incident;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** a = (name, labels, severity, t_start). */
public record Alert(String name, Map<String, String> labels, String severity, Instant startsAt, String status,
        Map<String, String> annotations) {

    public static final String FIRING = "firing";

    /** Метки, где может стоять имя сервиса (KafkaConsumerLag — group, рестарты — контейнер). */
    private static final List<String> SERVICE_LABELS = List.of("service_name", "service", "group", "k8s_deployment_name",
            "k8s_container_name", "container", "job");

    public Alert {
        annotations = annotations == null ? Map.of() : annotations;
        // Точность PostgreSQL: иначе повтор алерта с наносекундами не совпал бы с сохранённым.
        startsAt = startsAt.truncatedTo(ChronoUnit.MICROS);
    }

    public boolean firing() {
        return FIRING.equals(status);
    }

    /** Сервис, на который указывает алерт. */
    public Optional<String> service() {
        return SERVICE_LABELS.stream().map(labels::get).filter(v -> v != null && !v.isBlank()).findFirst();
    }

    /** Одно и то же срабатывание: те же метки и начало. Повторная доставка меняет только прочие поля. */
    public boolean sameOccurrence(Alert other) {
        return labels.equals(other.labels) && startsAt.equals(other.startsAt);
    }
}
