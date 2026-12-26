package ru.vkr.rca.app.oneshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Граф вызовов G = (V, E) за W и B (docs/4.2, раздел 3): ребро u → v «u вызывает v» со статистикой
 * вызовов и ошибок отдельно для B и W. Виртуальные вершины переименовываются по таблице (решение 47),
 * служебные — выбрасываются.
 */
public final class CallGraph {

    /** Ребро с числом вызовов и ошибок за окна; declared — описано вручную, статистики нет. */
    public record EdgeStat(String client, String server, String type, double reqB, double failB, double reqW, double failW,
            boolean declared) {

        public double failRatioW() {
            return reqW > 0 ? failW / reqW : 0;
        }

        public double failRatioB() {
            return reqB > 0 ? failB / reqB : 0;
        }
    }

    private final Map<String, EdgeStat> edges = new LinkedHashMap<>();
    private final Map<String, Set<String>> out = new HashMap<>();
    private final Map<String, Set<String>> in = new HashMap<>();

    public static final CallGraph EMPTY = new CallGraph();

    /** Одно ребро из {@code service_graph}: client, server, type, requests, failed; declared — описано вручную. */
    public record RawEdge(String client, String server, String type, double requests, double failed, boolean declared) {
    }

    public static CallGraph of(List<RawEdge> baseline, List<RawEdge> window, Map<String, String> aliases, Collection<String> ignore) {
        CallGraph g = new CallGraph();
        Map<String, double[]> acc = new LinkedHashMap<>();
        Map<String, String> types = new HashMap<>();
        Set<String> declared = new java.util.HashSet<>();
        for (int pass = 0; pass < 2; pass++) {
            for (RawEdge e : pass == 0 ? baseline : window) {
                String c = aliases.getOrDefault(e.client(), e.client());
                String s = aliases.getOrDefault(e.server(), e.server());
                if (c.equals(s) || ignore.contains(c) || ignore.contains(s)) {
                    continue;
                }
                String key = c + "|" + s;
                double[] a = acc.computeIfAbsent(key, k -> new double[4]);
                a[pass * 2] += e.requests();
                a[pass * 2 + 1] += e.failed();
                types.putIfAbsent(key, e.type());
                if (e.declared()) {
                    declared.add(key);
                }
            }
        }
        acc.forEach((key, a) -> {
            String[] cs = key.split("\\|", 2);
            if (a[0] + a[2] <= 0 && !declared.contains(key)) {
                return;
            }
            g.edges.put(key, new EdgeStat(cs[0], cs[1], types.get(key), a[0], a[1], a[2], a[3], declared.contains(key)));
            g.out.computeIfAbsent(cs[0], k -> new TreeSet<>()).add(cs[1]);
            g.in.computeIfAbsent(cs[1], k -> new TreeSet<>()).add(cs[0]);
        });
        return g;
    }

    public boolean isEmpty() {
        return edges.isEmpty();
    }

    public Collection<EdgeStat> edges() {
        return edges.values();
    }

    public Set<String> nodes() {
        Set<String> n = new TreeSet<>(out.keySet());
        n.addAll(in.keySet());
        return n;
    }

    public boolean contains(String v) {
        return out.containsKey(v) || in.containsKey(v);
    }

    /** Кого вызывает v. */
    public Set<String> callees(String v) {
        return out.getOrDefault(v, Set.of());
    }

    public Set<String> callers(String v) {
        return in.getOrDefault(v, Set.of());
    }

    /**
     * Кандидаты: от {@code anchors} вниз по рёбрам (кого вызывают) до глубины dDown, вверх — до dUp.
     * Возвращает вершину → глубину вниз (вверх — со знаком минус).
     */
    public Map<String, Integer> neighbourhood(Collection<String> anchors, int dDown, int dUp) {
        Map<String, Integer> depth = new LinkedHashMap<>();
        anchors.forEach(a -> depth.put(a, 0));
        bfs(anchors, dDown, true, depth);
        bfs(anchors, dUp, false, depth);
        return depth;
    }

    private void bfs(Collection<String> anchors, int max, boolean down, Map<String, Integer> depth) {
        Deque<String> q = new ArrayDeque<>(anchors);
        Map<String, Integer> d = new HashMap<>();
        anchors.forEach(a -> d.put(a, 0));
        while (!q.isEmpty()) {
            String v = q.poll();
            int dv = d.get(v);
            if (dv >= max) {
                continue;
            }
            for (String u : down ? callees(v) : callers(v)) {
                if (!d.containsKey(u)) {
                    d.put(u, dv + 1);
                    depth.putIfAbsent(u, down ? dv + 1 : -(dv + 1));
                    q.add(u);
                }
            }
        }
    }

    /** Рёбра, у которых оба конца — среди {@code nodes}. */
    public List<EdgeStat> among(Set<String> nodes) {
        List<EdgeStat> r = new ArrayList<>();
        for (EdgeStat e : edges.values()) {
            if (nodes.contains(e.client()) && nodes.contains(e.server())) {
                r.add(e);
            }
        }
        return r;
    }
}
