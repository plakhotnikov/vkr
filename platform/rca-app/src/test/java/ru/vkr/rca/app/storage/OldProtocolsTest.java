package ru.vkr.rca.app.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import ru.vkr.rca.app.PostgresContainer;
import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.domain.answer.Hypothesis;
import ru.vkr.rca.app.domain.evaluation.StepHit;
import ru.vkr.rca.app.domain.run.RunFilter;
import ru.vkr.rca.app.domain.run.RunRecord;
import ru.vkr.rca.app.domain.run.StopReason;

/** Протоколы, записанные до рефакторинга (схема V1), читаются после миграции. */
@Testcontainers(disabledWithoutDocker = true)
class OldProtocolsTest {

    @Test
    void protocolsOfVersion1AreReadable() {
        PostgreSQLContainer postgres = PostgresContainer.started();
        JdbcClient admin = JdbcClient.create(dataSource(postgres, postgres.getDatabaseName()));
        admin.sql("drop database if exists old_protocols").update();
        admin.sql("create database old_protocols").update();
        PGSimpleDataSource source = dataSource(postgres, "old_protocols");
        Flyway.configure().dataSource(source).target("1").load().migrate();
        JdbcClient db = JdbcClient.create(source);
        db.sql(TestData.resource("fixtures/protocols-v1.sql")).update();
        Flyway.configure().dataSource(source).load().migrate();

        Columns columns = new Columns(JsonMapper.builder().build());
        RowMapper mapper = Mappers.getMapper(RowMapper.class);
        RunRepository runs = new RunRepository(db, columns, mapper, new HypothesisTable(db), new IncidentRepository(db, columns));

        RunRecord stepwise = runs.find("old-s5").orElseThrow();
        assertThat(stepwise.steps().getFirst().hypotheses()).extracting(Hypothesis::service).containsExactly("checkout");
        assertThat(stepwise.steps().getFirst().toolCalls().getFirst().id()).isEqualTo("R1");
        assertThat(stepwise.evaluation().byStep()).containsExactly(new StepHit(1, false, true));
        assertThat(stepwise.limits().maxTime()).hasMinutes(5);
        assertThat(stepwise.answer().missing()).containsExactly("traces");
        assertThat(stepwise.error()).isNull();

        // Старая версия сохраняла и неизвестный источник, и текст исключения, а кода ошибки не было.
        RunRecord failed = runs.find("old-error").orElseThrow();
        assertThat(failed.stopReason()).isEqualTo(StopReason.ERROR);
        assertThat(failed.conditions().disabledSources()).containsExactly("xx");
        assertThat(failed.error().code()).isNull();
        assertThat(failed.error().message()).startsWith("IllegalStateException");
        assertThat(new RunSummaryReader(db, columns, mapper).find(new RunFilter(null, null, null, null))).extracting("runId")
                .isEqualTo(List.of("old-s5", "old-error"));
    }

    private static PGSimpleDataSource dataSource(PostgreSQLContainer postgres, String database) {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setServerNames(new String[] {postgres.getHost()});
        source.setPortNumbers(new int[] {postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)});
        source.setDatabaseName(database);
        source.setUser(postgres.getUsername());
        source.setPassword(postgres.getPassword());
        return source;
    }
}
