package ru.vkr.rca.telemetry.provider;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

final class Http {

    private Http() {
    }

    static RestClient client(String baseUrl) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .proxy(HttpClient.Builder.NO_PROXY) // port-forward на localhost, прокси хоста не нужен
                .build();
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(http);
        rf.setReadTimeout(Duration.ofSeconds(30));
        return RestClient.builder().baseUrl(baseUrl).requestFactory(rf).build();
    }

    /** Шаг ряда так, чтобы точек было не больше ~60. */
    static String stepFor(Instant start, Instant end) {
        long seconds = Math.max(15, Duration.between(start, end).toSeconds() / 60);
        return seconds + "s";
    }

    static long nanos(Instant t) {
        return t.getEpochSecond() * 1_000_000_000L + t.getNano();
    }
}
