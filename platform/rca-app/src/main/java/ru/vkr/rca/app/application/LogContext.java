package ru.vkr.rca.app.application;

import org.slf4j.MDC;

/** ID инцидента и запуска в каждой строке журнала (logging.pattern.correlation). */
final class LogContext {

    private static final String INCIDENT = "incidentId";
    private static final String RUN = "runId";

    private LogContext() {
    }

    static MDC.MDCCloseable incident(String id) {
        return MDC.putCloseable(INCIDENT, id);
    }

    static MDC.MDCCloseable run(String id) {
        return MDC.putCloseable(RUN, id);
    }
}
