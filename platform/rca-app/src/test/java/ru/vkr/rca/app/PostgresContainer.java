package ru.vkr.rca.app;

import org.testcontainers.postgresql.PostgreSQLContainer;

/** Один PostgreSQL на все тесты: контейнер останавливает Testcontainers в конце. */
public final class PostgresContainer {

    private static final PostgreSQLContainer INSTANCE = new PostgreSQLContainer("postgres:18");

    private PostgresContainer() {
    }

    public static synchronized PostgreSQLContainer started() {
        if (!INSTANCE.isRunning()) {
            INSTANCE.start();
        }
        return INSTANCE;
    }
}
