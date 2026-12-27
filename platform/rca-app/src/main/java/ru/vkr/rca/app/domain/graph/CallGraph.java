package ru.vkr.rca.app.domain.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Граф вызовов G = (V, E) за W и B (docs/4.2, раздел 3): ребро u → v «u вызывает v» со статистикой
 * вызовов и ошибок отдельно для B и W. Виртуальные вершины переименовываются по таблице (решение 47),
 * служебные — выбрасываются.
 */
public final class CallGraph {

    /** Ребро с числом вызовов и ошибок за окна; declared — описано вручную, статистики нет. */
    public record EdgeStat(String client, String server, String type, double reqB, double failB, double reqW, double failW,
            boolean declared) {

        private static final String MESSAGING = "messaging_system";

        /** Связь через очередь сообщений. */
        public boolean async() {
            return MESSAGING.equals(type);
        }

        public double failRatioW() {
            return reqW > 0 ? failW / reqW : 0;
        }

        public double failRatioB() {
            return reqB > 0 ? failB / reqB : 0;
        }
    }

    /** Одно ребро из {@code service_graph}: client, server, type, requests, failed; declared — описано вручную. */
    public record RawEdge(String client, String server, String type, double requests, double failed, boolean declared) {
    }

    private record Link(String client, String server) {
    }

    /** Накопленная статистика ребра. */
    private static final class Totals {

        private String type;
        private boolean declared;
        private double baselineRequests;
        private double baselineFailed;
        private double windowRequests;
        private double windowFailed;

        boolean known() {
            return declared || baselineRequests + windowRequests > 0;
        }
    }

    public static final CallGraph EMPTY = new CallGraph();

    private final List<EdgeStat> edges = new ArrayList<>();
    private final Map<String, Set<String>> callees = new HashMap<>();
    private final Map<String, Set<String>> callers = new HashMap<>();

    /**
     * @param aliases виртуальная вершина → сервис
     * @param ignore служебные вершины
     */
    public static CallGraph of(List<RawEdge> baseline, List<RawEdge> window, Map<String, String> aliases, Collection<String> ignore) {
        Map<Link, Totals> totals = new LinkedHashMap<>();
        collect(baseline, aliases, ignore, totals, (total, edge) -> {
            total.baselineRequests += edge.requests();
            total.baselineFailed += edge.failed();
        });
        collect(window, aliases, ignore, totals, (total, edge) -> {
            total.windowRequests += edge.requests();
            total.windowFailed += edge.failed();
        });
        CallGraph graph = new CallGraph();
        totals.forEach((link, total) -> {
            if (total.known()) {
                graph.add(new EdgeStat(link.client(), link.server(), total.type, total.baselineRequests, total.baselineFailed,
                        total.windowRequests, total.windowFailed, total.declared));
            }
        });
        return graph;
    }

    private static void collect(List<RawEdge> edges, Map<String, String> aliases, Collection<String> ignore, Map<Link, Totals> totals,
            BiConsumer<Totals, RawEdge> add) {
        for (RawEdge edge : edges) {
            Link link = new Link(aliases.getOrDefault(edge.client(), edge.client()), aliases.getOrDefault(edge.server(), edge.server()));
            if (link.client().equals(link.server()) || ignore.contains(link.client()) || ignore.contains(link.server())) {
                continue;
            }
            Totals total = totals.computeIfAbsent(link, l -> new Totals());
            if (total.type == null) {
                total.type = edge.type();
            }
            total.declared |= edge.declared();
            add.accept(total, edge);
        }
    }

    private void add(EdgeStat edge) {
        edges.add(edge);
        callees.computeIfAbsent(edge.client(), client -> new TreeSet<>()).add(edge.server());
        callers.computeIfAbsent(edge.server(), server -> new TreeSet<>()).add(edge.client());
    }

    public boolean isEmpty() {
        return edges.isEmpty();
    }

    public List<EdgeStat> edges() {
        return Collections.unmodifiableList(edges);
    }

    public boolean contains(String service) {
        return callees.containsKey(service) || callers.containsKey(service);
    }

    /** Кого вызывает сервис. */
    public Set<String> callees(String service) {
        return callees.getOrDefault(service, Set.of());
    }

    private Set<String> callers(String service) {
        return callers.getOrDefault(service, Set.of());
    }

    /**
     * Кандидаты: от {@code anchors} вниз по рёбрам (кого вызывают) до глубины maxDown, вверх — до maxUp.
     * Возвращает вершину → глубину вниз (вверх — со знаком минус).
     */
    public Map<String, Integer> neighbourhood(Collection<String> anchors, int maxDown, int maxUp) {
        Map<String, Integer> depth = new LinkedHashMap<>();
        distances(anchors, maxDown, this::callees).forEach(depth::putIfAbsent);
        distances(anchors, maxUp, this::callers).forEach((service, distance) -> depth.putIfAbsent(service, -distance));
        return depth;
    }

    /** Обход в ширину: вершина → число рёбер до ближайшей из {@code anchors}. */
    private static Map<String, Integer> distances(Collection<String> anchors, int max, Function<String, Set<String>> neighbours) {
        Map<String, Integer> distance = new LinkedHashMap<>();
        anchors.forEach(anchor -> distance.put(anchor, 0));
        Deque<String> queue = new ArrayDeque<>(anchors);
        while (!queue.isEmpty()) {
            String service = queue.poll();
            int next = distance.get(service) + 1;
            if (next > max) {
                continue;
            }
            for (String neighbour : neighbours.apply(service)) {
                if (distance.putIfAbsent(neighbour, next) == null) {
                    queue.add(neighbour);
                }
            }
        }
        return distance;
    }

    /** Рёбра, у которых оба конца — среди {@code services}. */
    public List<EdgeStat> among(Set<String> services) {
        return edges.stream().filter(e -> services.contains(e.client()) && services.contains(e.server())).toList();
    }
}
