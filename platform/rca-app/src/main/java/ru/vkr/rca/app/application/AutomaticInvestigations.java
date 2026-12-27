package ru.vkr.rca.app.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import ru.vkr.rca.app.config.RcaProperties;

/** Расследование сразу после создания инцидента (vkr.rca.auto-investigate) — в фоне, webhook его не ждёт. */
@Component
class AutomaticInvestigations {

    private static final Logger log = LoggerFactory.getLogger(AutomaticInvestigations.class);

    private final InvestigationService investigations;
    private final ThreadPoolTaskExecutor executor;
    private final boolean enabled;

    AutomaticInvestigations(InvestigationService investigations, ThreadPoolTaskExecutor investigationExecutor, RcaProperties props) {
        this.investigations = investigations;
        this.executor = investigationExecutor;
        this.enabled = props.autoInvestigate();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(IncidentCreated event) {
        if (!enabled) {
            return;
        }
        try {
            executor.execute(() -> investigate(event.incidentId()));
        } catch (TaskRejectedException e) {
            log.error("очередь расследований полна или приложение останавливается: инцидент {} запустите вручную", event.incidentId());
        }
    }

    private void investigate(String incidentId) {
        try (MDC.MDCCloseable incidentTag = LogContext.incident(incidentId)) {
            investigations.investigateAutomatically(incidentId);
        } catch (RuntimeException e) {
            log.error("автоматическое расследование инцидента {} не сохранено", incidentId, e);
        }
    }
}
