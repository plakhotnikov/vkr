package ru.vkr.rca.telemetry.model;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Интервал запроса. Правило ограждения (docs/4.4, раздел 5): время запроса не позже конца окна W.
 * Конец окна передаёт платформа ({@code notAfter}); относительное время («-15m») — от него.
 */
public record TimeRange(Instant start, Instant end) {

    private static final Pattern REL = Pattern.compile("^-?(\\d+)([smhd])$");

    public static TimeRange resolve(String start, String end, String notAfter, Duration defaultSpan) {
        Instant limit = notAfter == null || notAfter.isBlank() ? Instant.now() : parse(notAfter, Instant.now());
        Instant e = min(end == null || end.isBlank() ? limit : parse(end, limit), limit);
        Instant s = start == null || start.isBlank() ? e.minus(defaultSpan) : min(parse(start, limit), limit);
        if (!s.isBefore(e)) {
            s = e.minus(Duration.ofMinutes(15));
        }
        return new TimeRange(s, e);
    }

    static Instant parse(String value, Instant anchor) {
        String v = value.trim();
        Matcher m = REL.matcher(v);
        if (m.matches()) {
            long n = Long.parseLong(m.group(1));
            Duration d = switch (m.group(2)) {
                case "s" -> Duration.ofSeconds(n);
                case "m" -> Duration.ofMinutes(n);
                case "h" -> Duration.ofHours(n);
                default -> Duration.ofDays(n);
            };
            return anchor.minus(d);
        }
        if (v.matches("^\\d+(\\.\\d+)?$")) {
            double x = Double.parseDouble(v);
            if (x > 1e17) {
                return Instant.ofEpochSecond(0, (long) x);
            }
            return Instant.ofEpochMilli((long) (x * (x > 1e11 ? 1 : 1000)));
        }
        try {
            return Instant.parse(v);
        } catch (DateTimeParseException ex) {
            return java.time.OffsetDateTime.parse(v).toInstant();
        }
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    public Duration length() {
        return Duration.between(start, end);
    }
}
