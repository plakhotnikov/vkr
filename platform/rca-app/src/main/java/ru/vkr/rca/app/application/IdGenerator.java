package ru.vkr.rca.app.application;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** Читаемые ID: время и случайный хвост. Одного времени мало — одновременные запросы получали бы одинаковый ID. */
@Component
class IdGenerator {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC);
    private static final int RANDOM_CHARS = 8;

    private final Clock clock;

    IdGenerator(Clock clock) {
        this.clock = clock;
    }

    String alertIncident() {
        return "inc-" + timestamp() + "-" + random();
    }

    String manualIncident() {
        return "manual-" + timestamp() + "-" + random();
    }

    String run(String strategy) {
        return timestamp() + "-" + strategy.toLowerCase(Locale.ROOT) + "-" + random();
    }

    private String timestamp() {
        return TIMESTAMP.format(Instant.now(clock));
    }

    private static String random() {
        return UUID.randomUUID().toString().substring(0, RANDOM_CHARS);
    }
}
