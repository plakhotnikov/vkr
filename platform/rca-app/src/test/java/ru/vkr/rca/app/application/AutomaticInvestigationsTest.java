package ru.vkr.rca.app.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import ru.vkr.rca.app.ApplicationTest;

/** Автоматический запуск по webhook: в фоне, после коммита, один на инцидент. */
@TestPropertySource(properties = {"vkr.rca.auto-investigate=true", "vkr.rca.background.parallelism=1", "vkr.rca.background.queue-capacity=1"})
@ExtendWith(OutputCaptureExtension.class)
class AutomaticInvestigationsTest extends ApplicationTest {

    private void deliver(String group) throws Exception {
        mvc.perform(post("/alerts").contentType(APPLICATION_JSON).content("""
                {"groupKey":"%s","status":"firing","alerts":[{"status":"firing","startsAt":"%s",
                "labels":{"alertname":"A","service_name":"checkout"}}]}""".formatted(group, Instant.now().minusSeconds(300).truncatedTo(ChronoUnit.HOURS))))
                .andExpect(status().isOk());
    }

    @Test
    void repeatedDeliveryStartsOneRunOutsideTheTransaction() throws Exception {
        AtomicBoolean transaction = new AtomicBoolean(true);
        AtomicReference<String> runTag = new AtomicReference<>();
        when(llm.structured(any(), any(), any(), anyInt(), any())).thenAnswer(call -> {
            transaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            runTag.set(MDC.get("runId"));
            return reply(ANSWER);
        });
        for (int i = 0; i < 3; i++) {
            deliver("g");
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> count("run") == 1);
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> count("run") == 1);
        assertThat(count("incident")).isEqualTo(1);
        assertThat(transaction).isFalse();
        assertThat(db.sql("select id from run").query(String.class).single()).isEqualTo(runTag.get());
    }

    /** Один работает, один ждёт, третьему места нет: webhook всё равно отвечает, инцидент сохранён, отказ — в журнале. */
    @Test
    void fullQueueDoesNotBreakTheWebhook(CapturedOutput output) throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        when(telemetry.callUnclipped(eq("get_signals"), any(), any(), any())).thenAnswer(call -> {
            started.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
            throw new IllegalStateException("телеметрия недоступна");
        });
        try {
            deliver("g1");
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            deliver("g2");
            deliver("g3");
            assertThat(count("incident")).isEqualTo(3);
            assertThat(output).contains("очередь расследований полна");
        } finally {
            release.countDown();
        }
        // Неудачные расследования тоже сохраняются.
        await().atMost(Duration.ofSeconds(10)).until(() -> count("run") == 2);
        assertThat(db.sql("select distinct error_code from run").query(String.class).single()).isEqualTo("telemetry_failed");
    }
}
