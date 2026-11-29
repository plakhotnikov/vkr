package ru.vkr.rca.telemetry.model;

/** Ребро графа client → server за окно; connectionType: "" (sync), messaging_system, database, virtual_node. */
public record Edge(String client, String server, String connectionType, double requests, double failed, Provenance rho) {
}
