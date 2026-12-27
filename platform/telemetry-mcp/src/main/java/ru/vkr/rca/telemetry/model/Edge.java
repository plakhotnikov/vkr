package ru.vkr.rca.telemetry.model;

/**
 * Ребро графа client → server за окно; connectionType: "" (sync), messaging_system, database, virtual_node.
 *
 * @param declared ребро описано вручную, а не наблюдалось: статистики вызовов у него нет
 */
public record Edge(String client, String server, String connectionType, double requests, double failed, boolean declared,
        Provenance rho) {

    public Edge(String client, String server, String connectionType, double requests, double failed, Provenance rho) {
        this(client, server, connectionType, requests, failed, false, rho);
    }
}
