package ru.vkr.rca.app.application;

/** По webhook создан инцидент. Слушатели получают событие после коммита. */
record IncidentCreated(String incidentId) {
}
